package io.mrarm.irc.config;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import io.mrarm.irc.util.DefaultPreferences;
import android.util.Log;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.lingala.zip4j.ZipFile;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import io.mrarm.irc.util.FilePersistence;
import io.mrarm.irc.util.BackupArchive;
import io.mrarm.irc.util.BackupManifest;
import io.mrarm.irc.util.DiagnosticLog;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Collections;
import android.util.AtomicFile;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.android.storage.SQLiteMiscStorage;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.identity.IdentityArchiveImport;
import io.mrarm.irc.identity.PrivateHistoryManager;
import io.mrarm.irc.lua.LuaScriptStore;
import io.mrarm.irc.lua.LuaScriptDispatcher;
import io.mrarm.irc.setting.ListWithCustomSetting;
import io.mrarm.irc.util.theme.ThemeBackup;
import io.mrarm.irc.util.theme.ThemeManager;
import io.mrarm.irc.util.theme.UserPresetStore;

public class BackupManager {
    private static final ThreadLocal<Boolean> RECOVERING=ThreadLocal.withInitial(()->false);

    /** Aggregate restore measurements. These fields contain sizes and counts only, never payload data. */
    interface PerformanceObserver {
        void onPhase(String phase,long durationMs,long bytes,long items);
    }
    private static volatile PerformanceObserver performanceObserver;
    static void setPerformanceObserver(PerformanceObserver observer) { performanceObserver=observer; }
    public interface ProgressListener { void onPhase(String phase); }
    private static volatile ProgressListener progressListener;
    public static void setProgressListener(ProgressListener listener) { progressListener=listener; }
    private static void reportProgress(String phase) {
        ProgressListener listener=progressListener;
        if(listener!=null)listener.onPhase(phase);
    }
    private static void reportPhase(Context context,String phase,long startedNanos,long bytes,long items) {
        long durationMs=Math.max(0,(System.nanoTime()-startedNanos)/1_000_000L);
        PerformanceObserver observer=performanceObserver;
        if(observer!=null)observer.onPhase(phase,durationMs,Math.max(0,bytes),Math.max(0,items));
        if(DiagnosticLog.isEnabled(context))DiagnosticLog.i(context,"BACKUP",()->
                "phase="+phase+" duration_ms="+durationMs+" bytes="+Math.max(0,bytes)+
                        " items="+Math.max(0,items));
    }

    private static long archiveBytes(BackupArchive archive) {
        long result=0;
        for(String name:archive.names()) {
            try {
                long size=archive.uncompressedSize(name);
                if(Long.MAX_VALUE-result<size)return Long.MAX_VALUE;
                result+=size;
            } catch(IOException ignored) { return 0; }
        }
        return result;
    }

    private static final String BACKUP_PREFERENCES_PATH = "preferences.json";
    private static final String BACKUP_PREF_NUMBER_TYPES = "preference_number_types.json";
    private static final String BACKUP_PREF_VALUES_PREFIX = "pref_values/";
    private static final String BACKUP_SERVER_ORDER_PATH = "server_order.json";
    private static final String BACKUP_SERVER_PREFIX = "servers/server-";
    private static final String BACKUP_SERVER_SUFFIX = ".json";
    private static final String BACKUP_SERVER_CERTS_PREFIX = "servers/server-certs-";
    private static final String BACKUP_SERVER_CERTS_SUFFIX = ".jks";
    private static final String BACKUP_NOTIFICATION_RULES_PATH = "notification_rules.json";
    private static final String BACKUP_COMMAND_ALIASES_PATH = "command_aliases.json";
    private static final String BACKUP_USER_PRESETS_PATH = "user_presets.json";
    private static final String BACKUP_PREFERENCE_CATEGORY_PREFIX = "preferences/";

    public static synchronized void createBackup(Context context, File file, String password) throws IOException {
        createBackup(context,file,password,BackupManifest.CATEGORIES);
    }

    public static synchronized void createBackup(Context context, File file, String password,
                                                 Set<String> requestedCategories) throws IOException {
        long exportStarted=System.nanoTime();
        Set<String> selected=BackupManifest.normalizeSelection(requestedCategories,null);
        if(requestedCategories==null||!selected.equals(requestedCategories))
            throw new IOException("Backup category selection is invalid or missing a dependency");
        reportProgress("export.prepare");
        // Stage in the destination directory: a failed export must not replace
        // a previously valid backup, and the final rename stays on one filesystem.
        File staging = Files.createTempDirectory(file.getAbsoluteFile().getParentFile().toPath(),
                ".tiarca-backup-").toFile();
        File candidate = new File(staging, "backup.zip");
        try {
            writeBackup(context, candidate, password, selected);
            try (FileOutputStream output = new FileOutputStream(candidate, true)) {
                output.getFD().sync();
            }
            replaceFile(candidate, file);
            reportPhase(context,"export.total",exportStarted,file.length(),selected.size());
        } finally {
            if (candidate.exists()) candidate.delete();
            staging.delete();
        }
    }

    private static void writeBackup(Context context, File file, String password,
                                    Set<String> selected) throws IOException {
        try (java.io.OutputStream output=new java.io.BufferedOutputStream(new FileOutputStream(file));
             BackupArchive.Writer archive=new BackupArchive.Writer(output,password,true)) {
            BackupPersistenceCatalog catalog=BackupPersistenceCatalog.get(context);
            Map<String,Map<String,Object>> preferences=exportPreferences(context,catalog,selected);
            for(String category:selected) {
                archive.markCategoryPresent(category);
                Map<String,Object> values=preferences.get(category);
                if(values!=null&&!values.isEmpty()) {
                    archive.put(BACKUP_PREFERENCE_CATEGORY_PREFIX+category+"/values.json",jsonStream(values));
                    archive.put(BACKUP_PREFERENCE_CATEGORY_PREFIX+category+"/number-types.json",
                            jsonStream(numberTypes(values)));
                }
            }
            // Preserve the established full-archive entry for older TIARCA readers.
            // It is emitted only when every category is selected, so it cannot
            // smuggle an omitted category into a selective archive.
            if(selected.containsAll(BackupManifest.CATEGORIES)) {
                Map<String,Object> values=new LinkedHashMap<>();
                for(Map<String,Object> category:preferences.values())values.putAll(category);
                archive.put(BACKUP_PREFERENCES_PATH,jsonStream(values));
                archive.put(BACKUP_PREF_NUMBER_TYPES,jsonStream(numberTypes(values)));
            }

            ServerConfigManager configManager = ServerConfigManager.getInstance(context);
            if(selected.contains("servers")) {
                List<ServerConfigData> servers = configManager.getServers();
                List<String> serverOrder = new ArrayList<>();
                for (ServerConfigData data : servers) {
                    serverOrder.add(data.uuid.toString());
                    archive.put(BACKUP_SERVER_PREFIX + data.uuid + BACKUP_SERVER_SUFFIX,jsonStream(data));
                    File sslCertsFile = configManager.getServerSSLCertsFile(data.uuid);
                    synchronized (ServerCertificateManager.get(sslCertsFile)) {
                        if (hasCommittedFile(sslCertsFile)) {
                            try (InputStream input = new AtomicFile(sslCertsFile).openRead()) {
                                archive.put(BACKUP_SERVER_CERTS_PREFIX + data.uuid + BACKUP_SERVER_CERTS_SUFFIX,input);
                            }
                        }
                    }
                }
                archive.put(BACKUP_SERVER_ORDER_PATH,jsonStream(serverOrder));
            }

            if(selected.contains("general"))
                archive.put(BACKUP_NOTIFICATION_RULES_PATH,NotificationRuleManager.exportSettings(context));
            if(selected.contains("automation"))
                archive.put(BACKUP_COMMAND_ALIASES_PATH,CommandAliasManager.getInstance(context).exportSettings());

            if(selected.contains("interface")) {
                ThemeManager themeManager = ThemeManager.getInstance(context);
                ThemeBackup.export(context,themeManager,archive);
                archive.put(BACKUP_USER_PRESETS_PATH,jsonStream(
                        UserPresetStore.snapshotMarkedPresetIds(context).toArray(new String[0])));
                for (File f : SettingsHelper.getInstance(context).getCustomFiles())
                    archive.put(BACKUP_PREF_VALUES_PREFIX + f.getName(),f);
            }
            if(selected.contains("automation")) {
                // User-imported Lua sources are portable; activation and
                // privileged capabilities are destination-local consent.
                LuaScriptStore.get(context).exportToBackup(archive);
            }
            if(selected.contains("identity")) {
                IdentityArchive identities=IdentityArchive.get(context);
                if(identities.archiveInstance()!=null) {
                    File snapshot=File.createTempFile("identity-backup-", ".sqlite",context.getNoBackupFilesDir());
                    try {identities.snapshotTo(snapshot);archive.put("identity/identity-v2.sqlite",snapshot);}
                    finally {snapshot.delete();}
                }
            }
            if(selected.contains("pvt")||selected.contains("public"))
                writeHistoryBackup(context,archive,configManager.getServers(),
                        selected.contains("pvt"),selected.contains("public"));
        }
    }

    private static void writeHistoryBackup(Context context,BackupArchive.Writer archive,
            List<ServerConfigData> servers,boolean privateHistory,boolean publicHistory) throws IOException {
        ServerConfigManager configs=ServerConfigManager.getInstance(context);
        ServerConnectionManager connections=ServerConnectionManager.getInstance(context);
        for(ServerConfigData server:servers) {
            File dir=configs.getServerChatLogDir(server.uuid);
            if(privateHistory) {
                    File snapshot=File.createTempFile("pvt-backup-", ".db",context.getNoBackupFilesDir());
                    try {
                        long snapshotStarted=System.nanoTime();snapshotHistory(context,server.uuid,snapshot,true,false);
                        reportPhase(context,"export.history_snapshot_pvt",snapshotStarted,snapshot.length(),1);
                        long zipStarted=System.nanoTime();
                        archive.put("history/private/server-"+server.uuid+".db",snapshot);
                        reportPhase(context,"export.history_zip_pvt",zipStarted,snapshot.length(),1);
                    } finally {snapshot.delete();}
            }
            if(publicHistory) {
                    File snapshot=File.createTempFile("public-backup-", ".db",context.getNoBackupFilesDir());
                    try {
                        long snapshotStarted=System.nanoTime();snapshotHistory(context,server.uuid,snapshot,false,true);
                        reportPhase(context,"export.history_snapshot_public",snapshotStarted,snapshot.length(),1);
                        long zipStarted=System.nanoTime();
                        archive.put("history/public/server-"+server.uuid+".db",snapshot);
                        reportPhase(context,"export.history_zip_public",zipStarted,snapshot.length(),1);
                    } finally {snapshot.delete();}
            }
            if(publicHistory) {
                File misc=configs.getServerMiscDataFile(server.uuid);
                {
                    File snapshot=File.createTempFile("topic-backup-", ".db",context.getNoBackupFilesDir());
                    try {
                        ServerConnectionInfo live=connections.getConnection(server.uuid);
                        SQLiteMiscStorage storage=live==null?null:live.getSQLiteMiscStorage();
                        boolean temporary=storage==null;
                        if(temporary)storage=new SQLiteMiscStorage(misc);
                        try {await(storage.snapshotTo(snapshot));}
                        finally {if(temporary)storage.close();}
                        archive.put("history/public-metadata/server-"+server.uuid+".db",snapshot);
                    } finally {snapshot.delete();}
                }
            }
        }
    }

    private static boolean hasLegacyDailyHistory(File dir) {
        File[] files=dir.listFiles();
        if(files==null)return false;
        for(File file:files)if(file.isFile()&&file.getName().matches("messages-[0-9]{4}-[0-9]{2}-[0-9]{2}\\.db"))return true;
        return false;
    }

    private static void snapshotHistory(Context context,UUID server,File destination,
                                        boolean privateHistory,boolean publicHistory) throws IOException {
        ServerConnectionInfo live=ServerConnectionManager.getInstance(context).getConnection(server);
        SQLiteMessageStorageApi storage=live!=null&&live.getApiInstance()!=null
                &&live.getApiInstance().getMessageStorageApi() instanceof SQLiteMessageStorageApi
                ?(SQLiteMessageStorageApi)live.getApiInstance().getMessageStorageApi():null;
        boolean temporary=storage==null;
        if(temporary)storage=new SQLiteMessageStorageApi(ServerConfigManager.getInstance(context).getServerChatLogDir(server));
        try {
            await(storage.snapshotHistoryStreams(destination,privateHistory,publicHistory));
            SQLiteMessageStorageApi.validateHistorySnapshot(destination);
        }
        finally {if(temporary)storage.close();}
    }

    private static void await(java.util.concurrent.Future<?> future) throws IOException {
        try {future.get();}
        catch(InterruptedException error){Thread.currentThread().interrupt();throw new IOException("Backup interrupted",error);}
        catch(java.util.concurrent.ExecutionException error){throw new IOException("Storage backup failed",error.getCause());}
    }

    private static Map<String,String> numberTypes(Map<String,Object> values) {
        Map<String,String> result=new LinkedHashMap<>();
        for(Map.Entry<String,Object> entry:values.entrySet()) {
            Object value=entry.getValue();
            if(value instanceof Long)result.put(entry.getKey(),"long");
            else if(value instanceof Float)result.put(entry.getKey(),"float");
            else if(value instanceof Integer)result.put(entry.getKey(),"int");
        }
        return result;
    }

    public static boolean verifyBackupFile(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            BackupArchive archive=new BackupArchive(zipFile);
            if (archive.has(BackupManifest.PATH)) {
                if (!archive.encrypted(BackupManifest.PATH)) archive.validateIntegrity();
                return true;
            }
            return archive.has(BACKUP_PREFERENCES_PATH) || hasPortableSection(archive);
        } catch (IOException | RuntimeException e) {
            e.printStackTrace();
            return false;
        }
    }

    private static boolean hasPortableSection(BackupArchive archive) {
        for (String name : archive.names())
            if (name.startsWith(BACKUP_SERVER_PREFIX) || name.startsWith("themes/")
                    || name.startsWith("lua_scripts/") || name.startsWith(BACKUP_PREF_VALUES_PREFIX)
                    || name.equals(BACKUP_NOTIFICATION_RULES_PATH)
                    || name.equals(BACKUP_COMMAND_ALIASES_PATH)) return true;
        return false;
    }

    public static boolean isBackupPasswordProtected(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            BackupArchive archive=new BackupArchive(zipFile);
            for(String name:archive.names())if(archive.encrypted(name))return true;
            return false;
        } catch (IOException | RuntimeException e) {
            e.printStackTrace();
            return false;
        }
    }

    /** Validate and stage portable sections, then retain a complete pre-restore
     * snapshot for process-crash recovery before changing live data. */
    public static synchronized List<ServerConfigData> restoreBackup(Context context, File file, String password) throws IOException {
        return restoreBackup(context,file,password,null);
    }

    public static synchronized Set<String> availableCategories(File file,String password) throws IOException {
        try (ZipFile zipFile = new ZipFile(file, password == null ? null : password.toCharArray())) {
            BackupArchive archive=new BackupArchive(zipFile);
            archive.validateIntegrity();
            BackupManifest manifest=archive.manifest();
            if(manifest!=null) {
                Set<String> present=new HashSet<>();
                for(String id:BackupManifest.CATEGORIES)if(manifest.present(id))present.add(id);
                return present;
            }
            Set<String> result=new HashSet<>();
            if(archive.has(BACKUP_PREFERENCES_PATH))result.addAll(BackupManifest.CATEGORIES);
            for(String name:archive.names()) {
                if(name.startsWith(BACKUP_SERVER_PREFIX)||name.startsWith(BACKUP_SERVER_CERTS_PREFIX)
                        ||name.equals(BACKUP_SERVER_ORDER_PATH))result.add("servers");
                else if(name.startsWith("themes/")||name.startsWith("interface/")
                        ||name.equals(BACKUP_USER_PRESETS_PATH)||name.startsWith(BACKUP_PREF_VALUES_PREFIX))result.add("interface");
                else if(name.startsWith("lua_scripts/"))result.add("automation");
                else if(name.equals(BACKUP_COMMAND_ALIASES_PATH))result.add("automation");
                else if(name.equals(BACKUP_NOTIFICATION_RULES_PATH))result.add("general");
                else if(name.startsWith("identity/"))result.add("identity");
                else if(name.startsWith("history/private/"))result.add("pvt");
                else if(name.startsWith("history/public/"))result.add("public");
            }
            return BackupManifest.normalizeSelection(result,null);
        } catch (RuntimeException error) {
            throw new IOException("Unable to restore backup",error);
        }
    }

    /** Changes that can cause later history/identity maintenance to delete local data. */
    public static synchronized List<String> restrictiveRetentionChanges(Context context,File file,String password,
                                                                         Set<String> requested) throws IOException {
        try(ZipFile zip=new ZipFile(file,password==null?null:password.toCharArray())) {
            BackupArchive archive=new BackupArchive(zip);archive.validateIntegrity();
            Set<String> available=availableCategories(archive);
            Set<String> selected=BackupManifest.normalizeSelection(requested,available);
            if(!selected.equals(requested))throw new IOException("Restore category selection is invalid or missing a dependency");
            Map<String,Object> incoming=new LinkedHashMap<>();
            BackupPersistenceCatalog catalog=BackupPersistenceCatalog.get(context);
            boolean categorized=false;
            for(String category:selected) {
                String path=BACKUP_PREFERENCE_CATEGORY_PREFIX+category+"/values.json";
                if(!archive.has(path))continue;
                categorized=true;
                Map<String,Object> values;
                try(Reader reader=archive.reader(path)) {
                    values=preparePreferences(context,reader,PreparedBackup.readNumberTypes(archive,
                            BACKUP_PREFERENCE_CATEGORY_PREFIX+category+"/number-types.json"));
                }
                for(Map.Entry<String,Object> entry:values.entrySet())
                    if(category.equals(catalog.category(entry.getKey())))incoming.put(entry.getKey(),entry.getValue());
            }
            if(!categorized&&archive.has(BACKUP_PREFERENCES_PATH))try(Reader reader=archive.reader(BACKUP_PREFERENCES_PATH)) {
                Map<String,Object> legacy=preparePreferences(context,reader,
                        PreparedBackup.readNumberTypes(archive,BACKUP_PREF_NUMBER_TYPES));
                for(Map.Entry<String,Object> entry:legacy.entrySet()) {
                    String category=catalog.category(entry.getKey());
                    if(category!=null&&selected.contains(category))incoming.put(entry.getKey(),entry.getValue());
                }
            }
            List<String> result=new ArrayList<>();
            addRestrictiveChange(context,incoming,result,io.mrarm.irc.identity.PrivateHistoryManager.RETENTION,"PVT: retention",false,false);
            addRestrictiveChange(context,incoming,result,io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_RETENTION,"Chat pubbliche: retention",false,false);
            addRestrictiveChange(context,incoming,result,io.mrarm.irc.identity.PrivateHistoryManager.PRIVATE_LIMIT_MB,"PVT: limite dimensione",true,false);
            addRestrictiveChange(context,incoming,result,io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_LIMIT_MB,"Chat pubbliche: limite dimensione",true,false);
            addRestrictiveChange(context,incoming,result,IdentityArchiveSettings.RETENTION,"Archivio identità: retention",false,true);
            addRestrictiveChange(context,incoming,result,IdentityArchiveSettings.SIZE_LIMIT_MB,"Archivio identità: limite dimensione",true,true);
            addRestrictiveChange(context,incoming,result,IdentityArchiveSettings.EXPIRY_DAYS,"Archivio identità: scadenza evidenze",true,true);
            return result;
        } catch(RuntimeException error) {throw new IOException("Unable to inspect restore retention",error);}
    }

    private static void addRestrictiveChange(Context context,Map<String,Object> incoming,List<String> result,
                                             String key,String label,boolean zeroDisables,boolean identity) {
        Object raw=incoming.get(key);if(!(raw instanceof Number))return;
        int next=((Number)raw).intValue();SharedPreferences prefs=DefaultPreferences.get(context);
        int current;
        if(identity&&key.equals(IdentityArchiveSettings.RETENTION))current=IdentityArchiveSettings.retentionDays(context);
        else if(identity&&key.equals(IdentityArchiveSettings.SIZE_LIMIT_MB))current=IdentityArchiveSettings.sizeLimitMb(context);
        else if(identity&&key.equals(IdentityArchiveSettings.EXPIRY_DAYS))current=IdentityArchiveSettings.expiryDays(context);
        else current=prefs.getInt(key,0);
        boolean stricter=zeroDisables?next>0&&(current==0||next<current):next>0&&(current==0||next<current);
        if(stricter)result.add(label+" ("+current+" → "+next+")");
    }

    public static synchronized List<ServerConfigData> restoreBackup(Context context, File file, String password,
                                                                     Set<String> requestedCategories) throws IOException {
        long restoreStarted=System.nanoTime();
        if(!RECOVERING.get()&&RestoreSafety.isIncomplete(context))recoverInterrupted(context);
        try (ZipFile zipFile = new ZipFile(file, password == null ? null : password.toCharArray())) {
            long openStarted=System.nanoTime();
            BackupArchive archive=new BackupArchive(zipFile);
            reportPhase(context,"restore.archive_open",openStarted,file.length(),archive.names().size());
            reportProgress("restore.validate");
            long integrityStarted=System.nanoTime();
            archive.validateIntegrity();
            reportPhase(context,"restore.archive_integrity",integrityStarted,archiveBytes(archive),archive.names().size());
            Set<String> available=availableCategories(archive);
            Set<String> selected=requestedCategories==null?available:
                    BackupManifest.normalizeSelection(requestedCategories,available);
            if(requestedCategories!=null&&!selected.equals(requestedCategories))
                throw new IOException("Restore category selection is invalid or missing a dependency");
            List<ServerConfigData> restoredServers = restoreArchive(context,archive,selected);
            reportPhase(context,"restore.total",restoreStarted,file.length(),selected.size());
            return restoredServers;
        } catch (RuntimeException error) {
            throw new IOException("Unable to restore backup",error);
        }
    }

    private static Set<String> availableCategories(BackupArchive archive) throws IOException {
        BackupManifest manifest=archive.manifest();
        if(manifest!=null) {
            Set<String> present=new HashSet<>();
            for(String id:BackupManifest.CATEGORIES)if(manifest.present(id))present.add(id);
            return present;
        }
        Set<String> result=new HashSet<>();
        if(archive.has(BACKUP_PREFERENCES_PATH))result.addAll(BackupManifest.CATEGORIES);
        for(String name:archive.names()) {
            if(name.startsWith(BACKUP_SERVER_PREFIX)||name.startsWith(BACKUP_SERVER_CERTS_PREFIX)
                    ||name.equals(BACKUP_SERVER_ORDER_PATH))result.add("servers");
            else if(name.startsWith("themes/")||name.startsWith("interface/")
                    ||name.equals(BACKUP_USER_PRESETS_PATH)||name.startsWith(BACKUP_PREF_VALUES_PREFIX))result.add("interface");
            else if(name.startsWith("lua_scripts/")||name.equals(BACKUP_COMMAND_ALIASES_PATH))result.add("automation");
            else if(name.equals(BACKUP_NOTIFICATION_RULES_PATH))result.add("general");
            else if(name.startsWith("identity/"))result.add("identity");
            else if(name.startsWith("history/private/"))result.add("pvt");
            else if(name.startsWith("history/public/"))result.add("public");
        }
        return BackupManifest.normalizeSelection(result,null);
    }

    private static List<ServerConfigData> restoreArchive(Context context,BackupArchive archive,Set<String> selected) throws IOException {
        // restoreBackup has already validated this same open ZipFile before
        // resolving categories. Re-reading every encrypted entry here repeated
        // the full decrypt/decompress/hash pass without protecting another
        // boundary; PreparedBackup still stages and validates every DB before
        // any live state is changed.
        BackupManifest manifest=archive.manifest();
        if (manifest == null && !archive.has(BACKUP_PREFERENCES_PATH) && !hasPortableSection(archive))
            throw new IOException("Backup archive contains no supported sections");
        long prepareStarted=System.nanoTime();
        reportProgress("restore.prepare");
        try (PreparedBackup prepared = PreparedBackup.read(context, archive,selected);
             ThemeBackup presetRestore = prepared.hasThemes ? ThemeBackup.prepare(context, archive) : null;
             LuaScriptStore.PreparedRestore luaRestore = prepared.hasLua
                     ? LuaScriptStore.get(context).prepareRestore(archive) : null) {
            reportPhase(context,"restore.stage_validate",prepareStarted,
                    prepared.stagedBytes(),prepared.stagedEntryCount());
            long ownerValidationStarted=System.nanoTime();
            validateHistoryAndIdentity(context,prepared);
            reportPhase(context,"restore.validate_owners",ownerValidationStarted,
                    stagedHistoryBytes(prepared),prepared.privateHistories.size());
            File recovery=RECOVERING.get()?null:new File(context.getNoBackupFilesDir(),"backup-restore-recovery.zip");
            if(!RECOVERING.get()) {
                long recoveryStarted=System.nanoTime();
                reportProgress("restore.recovery");
                try {createBackup(context,recovery,null,BackupManifest.CATEGORIES);}
                catch(IOException error){throw new IOException("Unable to create pre-restore recovery snapshot",error);}
                reportPhase(context,"restore.recovery_snapshot",recoveryStarted,
                        recovery.length(),ServerConfigManager.getInstance(context).getServers().size());
            }
            ensureRestoreSpace(context,prepared);
            try (RestoreSafety.Session session = RECOVERING.get()?RestoreSafety.beginRecovery(context):RestoreSafety.begin(context,recovery)) {
                long applyStarted=System.nanoTime();
                reportProgress("restore.apply");
                Map<String,Object> untouchedPreferences=preferencesNotBeingImported(context,prepared.preferences);
                ThemeManager themeManager = ThemeManager.getInstance(context);
                themeManager.beginBackupRestore();
                try {
                    // Finish any previously published local appearance operation
                    // before replacing preferences with a different backup.
                    ThemeBackup.recoverPending(context, themeManager.getThemesDir());
                    if (!prepared.servers.isEmpty())
                        ServerConnectionManager.getInstance(context).disconnectAndRemoveAllConnections(true);
                    ServerConfigManager manager = ServerConfigManager.getInstance(context);
                    if(RECOVERING.get()) {
                        Set<UUID> snapshotServers=new HashSet<>(prepared.servers.keySet());
                        for(ServerConfigData local:new ArrayList<>(manager.getServers()))
                            if(!snapshotServers.contains(local.uuid))manager.deleteServer(local,true);
                    }
                    // This is a general settings restore. A section omitted by
                    // an older archive cannot be interpreted as a delete request.

                    for (Map.Entry<String, File> entry : prepared.assets.entrySet()) {
                        reportProgress("restore.interface");
                        File directory = ListWithCustomSetting.getCustomFilesDir(context);
                        if (!directory.isDirectory()) throw new IOException("Custom preferences directory unavailable");
                        replaceFile(entry.getValue(), new File(directory, entry.getKey()));
                    }
                    if (prepared.preferencesPresent) {
                        reportProgress("restore.general");
                        applyPreferences(context, prepared.preferences);
                    }

                    applyIdentityAndHistories(context,prepared);

                    if(!prepared.servers.isEmpty())reportProgress("restore.servers");
                    for (ServerConfigData data : prepared.servers.values()) {
                        data.migrateLegacyProperties(ChatSettings.shouldHideJoinPartMessages());
                        manager.saveServerForRestore(data);
                        ServerCertificateManager helper = ServerCertificateManager.get(context, data.uuid);
                        File cert = prepared.certificates.get(data.uuid);
                        if (cert != null) {
                            try (InputStream input = new FileInputStream(cert)) {
                                helper.restoreKeyStore(input);
                            } catch (GeneralSecurityException error) {
                                throw new IOException("Unable to restore certificate exception store", error);
                            }
                        }
                    }

                    if (prepared.rules != null) reportProgress("restore.general");
                    if (prepared.rules != null && !NotificationRuleManager.mergeUserRuleSettings(context, prepared.rules))
                        throw new IOException("Unable to save restored notification rules");
                    CommandAliasManager aliasManager = CommandAliasManager.getInstance(context);
                    if (prepared.aliases != null && !aliasManager.mergeUserSettings(prepared.aliases))
                        throw new IOException("Unable to save restored command aliases");

                    if (luaRestore != null) {
                        reportProgress("restore.automation");
                        LuaScriptStore.get(context).restorePrepared(luaRestore);
                        LuaScriptDispatcher.get(context).reload();
                    }
                    if (presetRestore != null) presetRestore.install(themeManager, prepared.presetIds);

                    // Merge by stable server UUID. Servers absent from the source
                    // remain installed with their connection settings and history.
                    if (prepared.serverSectionPresent)
                        manager.applyAndPersistServerOrder(prepared.serverOrder);
                    // The default policy is merge. Preserve every local key that
                    // the payload did not explicitly supply, including keys whose
                    // owner server is absent from the source archive.
                    applyPreferences(context,untouchedPreferences);
                    // Identity, PVT/public history, notification counters,
                    // local protections, and omitted custom assets are not
                    // part of this legacy general-settings restore. In
                    // particular, never clear IEv2 as a side effect here.

                } finally {
                    try {
                        io.mrarm.irc.util.MessageBuilder.getInstance(context).reloadFormats();
                    } finally {
                        themeManager.endBackupRestore();
                    }
                }
                session.complete();
                reportPhase(context,"restore.apply",applyStarted,stagedHistoryBytes(prepared),prepared.servers.size());
                return new ArrayList<>(prepared.servers.values());
            }
        }
    }

    private static long stagedHistoryBytes(PreparedBackup prepared) {
        long total=0;
        for(File file:prepared.privateHistories.values())total+=file.length();
        for(File file:prepared.publicHistories.values())total+=file.length();
        for(File file:prepared.publicMetadata.values())total+=file.length();
        return total;
    }

    private static void ensureRestoreSpace(Context context,PreparedBackup prepared) throws IOException {
        long changed=0;
        List<File> files=new ArrayList<>();
        if(prepared.identityArchive!=null)files.add(prepared.identityArchive);
        files.addAll(prepared.privateHistories.values());files.addAll(prepared.publicHistories.values());
        files.addAll(prepared.publicMetadata.values());files.addAll(prepared.certificates.values());
        for(File file:files) {
            long size=file.length();
            if(Long.MAX_VALUE-changed<size)throw new IOException("Restore payload size overflow");
            changed+=size;
        }
        long reserve=changed>(Long.MAX_VALUE-8L*1024*1024)/2L?Long.MAX_VALUE:
                Math.max(16L*1024*1024,changed*2L+8L*1024*1024);
        long available=context.getNoBackupFilesDir().getUsableSpace();
        if(available<reserve)throw new IOException("Insufficient free space for a recoverable restore");
    }

    private static Map<String,Object> preferencesNotBeingImported(Context context,Map<String,Object> imported) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(Map.Entry<String,?> entry:DefaultPreferences.get(context).getAll().entrySet())
            if(!imported.containsKey(entry.getKey()))result.put(entry.getKey(),entry.getValue());
        return result;
    }

    /** Restore the durable pre-operation snapshot before any app store is opened. */
    public static void recoverInterrupted(Context context) throws IOException {
        if(!RestoreSafety.isIncomplete(context))return;
        File recovery=RestoreSafety.recoveryArchive(context);
        // Historical versions had a warning-only marker without rollback data.
        // Leave maintenance suspended and let an explicit restore replace it
        // with a recoverable session instead of making startup impossible.
        if(recovery==null)return;
        RECOVERING.set(true);
        try {restoreBackup(context,recovery,null,BackupManifest.CATEGORIES);}
        finally {RECOVERING.remove();}
    }

    private static void validateHistoryAndIdentity(Context context,PreparedBackup prepared) throws IOException {
        try {
            Set<String> localOwners=RECOVERING.get()?new HashSet<>():
                    new HashSet<>(PrivateHistoryManager.importOwnerInventory(context));
            addPreservedProtectedOwners(context,prepared.preferences,localOwners);
            Set<String> owners=new HashSet<>(localOwners);
            for(File history:prepared.privateHistories.values())
                owners.addAll(SQLiteMessageStorageApi.historyOwners(history));
            addEffectiveProtectedOwners(context,prepared.preferences,owners);
            if(prepared.identityArchive!=null)
                IdentityArchive.get(context).validateReplacement(prepared.identityArchive,localOwners,owners);
            else if(!prepared.privateHistories.isEmpty()||containsProtectedOwnerPreferences(prepared.preferences))
                IdentityArchive.get(context).validateCurrentHistoryOwners(owners);
            Set<UUID> localServers=new HashSet<>();
            for(ServerConfigData server:ServerConfigManager.getInstance(context).getServers())localServers.add(server.uuid);
            localServers.addAll(prepared.servers.keySet());
            Set<UUID> historyServers=new HashSet<>();
            historyServers.addAll(prepared.privateHistories.keySet());
            historyServers.addAll(prepared.publicHistories.keySet());
            historyServers.addAll(prepared.publicMetadata.keySet());
            if(!localServers.containsAll(historyServers))throw new IOException("History references a missing server UUID");
        } catch(IOException error){throw error;}
        catch(Exception error){throw new IOException("Unable to validate restored history owners",error);}
    }

    private static void addEffectiveProtectedOwners(Context context,Map<String,Object> imported,Set<String> owners) {
        Map<String,?> local=DefaultPreferences.get(context).getAll();
        for(Map.Entry<String,?> entry:local.entrySet()) {
            String key=entry.getKey();
            if(!key.startsWith(PrivateHistoryManager.PROTECTED_PREFIX)
                    ||key.startsWith(PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX))continue;
            Object value=imported.containsKey(key)?imported.get(key):entry.getValue();
            if(value instanceof Set)for(Object owner:(Set<?>)value)if(owner instanceof String)owners.add((String)owner);
        }
        for(Map.Entry<String,Object> entry:imported.entrySet()) {
            String key=entry.getKey();
            if(!local.containsKey(key)&&key.startsWith(PrivateHistoryManager.PROTECTED_PREFIX)
                    &&!key.startsWith(PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX)&&entry.getValue() instanceof Set)
                for(Object owner:(Set<?>)entry.getValue())if(owner instanceof String)owners.add((String)owner);
        }
    }

    /** Existing protected references that this restore will leave untouched still pin the local archive. */
    private static void addPreservedProtectedOwners(Context context,Map<String,Object> imported,Set<String> owners) {
        for(Map.Entry<String,?> entry:DefaultPreferences.get(context).getAll().entrySet()) {
            String key=entry.getKey();
            if(imported.containsKey(key)||!key.startsWith(PrivateHistoryManager.PROTECTED_PREFIX)
                    ||key.startsWith(PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX))continue;
            Object value=entry.getValue();
            if(value instanceof Set)for(Object owner:(Set<?>)value)if(owner instanceof String)owners.add((String)owner);
        }
    }

    private static boolean containsProtectedOwnerPreferences(Map<String,Object> values) {
        for(String key:values.keySet())if(key.startsWith(PrivateHistoryManager.PROTECTED_PREFIX)
                &&!key.startsWith(PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX))return true;
        return false;
    }

    private static void applyIdentityAndHistories(Context context,PreparedBackup prepared) throws IOException {
        try {
            if(prepared.identityArchive!=null) {
                reportProgress("restore.identity");
                if(!IdentityArchiveImport.begin())throw new IOException("Another identity import is active");
                try {
                    Set<String> localOwners=RECOVERING.get()?Collections.emptySet():
                            PrivateHistoryManager.importOwnerInventory(context);
                    Set<String> allOwners=RECOVERING.get()?stagedOwners(prepared.privateHistories):
                            unionOwners(context,prepared.privateHistories);
                    long identityStarted=System.nanoTime();
                    IdentityArchive.get(context).replaceFrom(prepared.identityArchive,localOwners,allOwners);
                    reportPhase(context,"restore.identity_replace",identityStarted,
                            prepared.identityArchive.length(),allOwners.size());
                }
                finally {IdentityArchiveImport.end();}
            }
            ServerConnectionManager connections=ServerConnectionManager.getInstance(context);
            Set<UUID> ids=new HashSet<>();ids.addAll(prepared.privateHistories.keySet());
            ids.addAll(prepared.publicHistories.keySet());
            if(RECOVERING.get())for(ServerConfigData server:ServerConfigManager.getInstance(context).getServers())ids.add(server.uuid);
            for(UUID id:ids) {
                ServerConnectionInfo live=connections.getConnection(id);
                SQLiteMessageStorageApi storage=live!=null&&live.getApiInstance()!=null
                        &&live.getApiInstance().getMessageStorageApi() instanceof SQLiteMessageStorageApi
                        ?(SQLiteMessageStorageApi)live.getApiInstance().getMessageStorageApi():null;
                boolean temporary=storage==null;
                if(temporary)storage=new SQLiteMessageStorageApi(ServerConfigManager.getInstance(context).getServerChatLogDir(id));
                try {
                    File pvt=prepared.privateHistories.get(id),pub=prepared.publicHistories.get(id);
                    if(RECOVERING.get()) {
                        if(pvt==null)await(storage.clearHistoryStreams(true,false));
                        else {
                            reportProgress("restore.pvt");
                            long historyStarted=System.nanoTime();
                            await(storage.restoreHistoryStreams(pvt,true,false,true));
                            reportPhase(context,"restore.history_pvt_replace",historyStarted,pvt.length(),1);
                        }
                        if(pub==null)await(storage.clearHistoryStreams(false,true));
                        else {
                            reportProgress("restore.public");
                            long historyStarted=System.nanoTime();
                            await(storage.restoreHistoryStreams(pub,false,true,true));
                            reportPhase(context,"restore.history_public_replace",historyStarted,pub.length(),1);
                        }
                    } else {
                        if(pvt!=null) {
                            reportProgress("restore.pvt");
                            long historyStarted=System.nanoTime();
                            await(storage.restoreHistoryStreams(pvt,true,false,false));
                            reportPhase(context,"restore.history_pvt_merge",historyStarted,pvt.length(),1);
                        }
                        if(pub!=null) {
                            reportProgress("restore.public");
                            long historyStarted=System.nanoTime();
                            await(storage.restoreHistoryStreams(pub,false,true,false));
                            reportPhase(context,"restore.history_public_merge",historyStarted,pub.length(),1);
                        }
                    }
                } finally {if(temporary)storage.close();}
            }
            Set<UUID> metadataIds=new HashSet<>(prepared.publicMetadata.keySet());
            if(RECOVERING.get())for(ServerConfigData server:ServerConfigManager.getInstance(context).getServers())metadataIds.add(server.uuid);
            for(UUID id:metadataIds) {
                File source=prepared.publicMetadata.get(id);
                File target=ServerConfigManager.getInstance(context).getServerMiscDataFile(id);
                SQLiteMiscStorage storage=new SQLiteMiscStorage(target);
                long metadataStarted=System.nanoTime();
                try {
                    if(source==null)await(storage.clearChannelMetadata());
                    else await(storage.mergeFrom(source,RECOVERING.get()));
                }finally{storage.close();}
                reportPhase(context,"restore.public_metadata",metadataStarted,source==null?0:source.length(),1);
            }
        } catch(IOException error){throw error;}
        catch(Exception error){throw new IOException("Unable to apply restored identity/history",error);}
    }

    private static Set<String> unionOwners(Context context,Map<UUID,File> staged) throws Exception {
        Set<String> owners=new HashSet<>(PrivateHistoryManager.importOwnerInventory(context));
        for(File file:staged.values())owners.addAll(SQLiteMessageStorageApi.historyOwners(file));
        return owners;
    }
    private static Set<String> stagedOwners(Map<UUID,File> staged) throws IOException {
        Set<String> owners=new HashSet<>();for(File file:staged.values())owners.addAll(SQLiteMessageStorageApi.historyOwners(file));return owners;
    }

    private static void replaceFile(File staged, File target) throws IOException {
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    /** Serialize before replacing; check Android AtomicFile's possibly logged rename failure. */
    static boolean hasCommittedFile(File file) {
        return file.isFile() || new File(file.getPath() + ".bak").isFile();
    }

    static boolean deleteAtomic(File file) {
        new AtomicFile(file).delete();
        // AtomicFile.delete() has no success result. Ensure deleted data
        // cannot be resurrected by a subsequent openRead().
        return !file.exists() && !new File(file.getPath() + ".bak").exists()
                && !new File(file.getPath() + ".new").exists();
    }

    static void writeAtomic(File target, byte[] data) throws IOException {
        FilePersistence.writeAtomic(new AtomicFile(target), data);
    }

    private static final class PreparedBackup implements AutoCloseable {
        final File staging;
        Map<String, Object> preferences;
        NotificationRuleManager.UserRuleSettings rules;
        List<CommandAliasManager.CommandAlias> aliases;
        final Map<UUID, ServerConfigData> servers = new LinkedHashMap<>();
        List<UUID> serverOrder;
        final Map<UUID, File> certificates = new LinkedHashMap<>();
        final Map<UUID, File> privateHistories = new LinkedHashMap<>();
        final Map<UUID, File> publicHistories = new LinkedHashMap<>();
        final Map<UUID, File> publicMetadata = new LinkedHashMap<>();
        final Map<String, File> assets = new LinkedHashMap<>();
        File identityArchive;
        Set<String> presetIds = Collections.emptySet();
        final Set<String> selected;
        boolean preferencesPresent;
        boolean serverSectionPresent;
        boolean hasThemes;
        boolean hasLua;

        private PreparedBackup(Context context,Set<String> selected) throws IOException {
            this.selected=new HashSet<>(selected);
            staging = Files.createTempDirectory(context.getNoBackupFilesDir().toPath(), "backup-restore-").toFile();
        }

        static PreparedBackup read(Context context, BackupArchive zip,Set<String> selected) throws IOException {
            PreparedBackup result = new PreparedBackup(context,selected);
            try {
                result.prepare(context, zip);
                return result;
            } catch (IOException | RuntimeException error) {
                result.close();
                throw error;
            }
        }

        private void prepare(Context context, BackupArchive zip) throws IOException {
            boolean anyLuaPayload=false;
            for(String name:zip.names())if(name.startsWith("lua_scripts/"))anyLuaPayload=true;
            if(anyLuaPayload&&!zip.has("lua_scripts/index.json"))
                throw new IOException("Lua backup payload is missing its script index");
            preferences = new LinkedHashMap<>();
            BackupPersistenceCatalog catalog=BackupPersistenceCatalog.get(context);
            boolean categorized=false;
            for(String category:selected) {
                String path=BACKUP_PREFERENCE_CATEGORY_PREFIX+category+"/values.json";
                if(!zip.has(path))continue;
                categorized=true;
                JsonObject types=readNumberTypes(zip,BACKUP_PREFERENCE_CATEGORY_PREFIX+category+"/number-types.json");
                try(Reader reader=zip.reader(path)) {
                    Map<String,Object> values=preparePreferences(context,reader,types);
                    for(Map.Entry<String,Object> entry:values.entrySet()) {
                        if(!category.equals(catalog.category(entry.getKey())))
                            throw new IOException("Preference is in the wrong backup category");
                        if(preferences.put(entry.getKey(),entry.getValue())!=null)
                            throw new IOException("Duplicate preference in backup");
                    }
                }
            }
            preferencesPresent=categorized;
            // Legacy full archives have no category-specific preference files.
            // Route only classified keys to categories selected by the user.
            if(!categorized&&zip.has(BACKUP_PREFERENCES_PATH)) {
                preferencesPresent=true;
                Map<String,Object> legacy;
                try(Reader reader=zip.reader(BACKUP_PREFERENCES_PATH)) {
                    legacy=preparePreferences(context,reader,readNumberTypes(zip,BACKUP_PREF_NUMBER_TYPES));
                }
                for(Map.Entry<String,Object> entry:legacy.entrySet()) {
                    String category=catalog.category(entry.getKey());
                    if(category!=null&&selected.contains(category))preferences.put(entry.getKey(),entry.getValue());
                }
            }
            if (selected.contains("general")&&zip.has(BACKUP_NOTIFICATION_RULES_PATH)) try (Reader reader = zip.reader(BACKUP_NOTIFICATION_RULES_PATH)) {
                rules = NotificationRuleManager.prepareUserRuleSettings(reader);
            }
            if (selected.contains("automation")&&zip.has(BACKUP_COMMAND_ALIASES_PATH)) try (Reader reader = zip.reader(BACKUP_COMMAND_ALIASES_PATH)) {
                aliases = CommandAliasManager.prepareUserSettings(reader);
            }
            if (selected.contains("interface")&&zip.has(BACKUP_USER_PRESETS_PATH)) {
                try (Reader reader = zip.reader(BACKUP_USER_PRESETS_PATH)) {
                    String[] ids = SettingsHelper.getGson().fromJson(reader, String[].class);
                    if (ids == null) throw new IOException("Invalid preset registry");
                    presetIds = new HashSet<>();
                    for (String id : ids) presetIds.add(parseUuid(id).toString());
                }
            }

            Object font = preferences.get(ChatSettings.PREF_FONT);
            String fontLeaf = null;
            if (font instanceof String && ListWithCustomSetting.isPrefCustomValue((String) font)) {
                File expected = ListWithCustomSetting.getCustomFile(staging, ChatSettings.PREF_FONT, (String) font);
                if (expected == null || !staging.equals(expected.getParentFile()) || !safeLeaf(expected.getName()))
                    throw new IOException("Invalid custom font reference");
                fontLeaf = expected.getName();
            }
            for (String name : zip.names()) {
                if (selected.contains("interface")&&(name.startsWith("themes/") || name.equals("interface/chat-background")
                        || name.equals(BACKUP_USER_PRESETS_PATH))) hasThemes = true;
                if (selected.contains("automation")&&name.equals("lua_scripts/index.json")) hasLua = true;
                if (selected.contains("servers")&&(name.startsWith(BACKUP_SERVER_PREFIX) || name.startsWith(BACKUP_SERVER_CERTS_PREFIX)
                        || name.equals(BACKUP_SERVER_ORDER_PATH))) serverSectionPresent = true;
                if (selected.contains("servers")&&name.startsWith(BACKUP_SERVER_CERTS_PREFIX) && name.endsWith(BACKUP_SERVER_CERTS_SUFFIX)) {
                    UUID id = parseUuid(name.substring(BACKUP_SERVER_CERTS_PREFIX.length(),
                            name.length() - BACKUP_SERVER_CERTS_SUFFIX.length()));
                    File staged = new File(staging, "cert-" + id);
                    zip.copy(name, staged, Long.MAX_VALUE);
                    try (InputStream input = new FileInputStream(staged)) {
                        java.security.KeyStore store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
                        store.load(input, null);
                    } catch (GeneralSecurityException error) {
                        throw new IOException("Invalid certificate exception store", error);
                    }
                    certificates.put(id, staged);
                } else if (selected.contains("servers")&&name.startsWith(BACKUP_SERVER_PREFIX) && name.endsWith(BACKUP_SERVER_SUFFIX)) {
                    UUID id = parseUuid(name.substring(BACKUP_SERVER_PREFIX.length(),
                            name.length() - BACKUP_SERVER_SUFFIX.length()));
                    try (Reader reader = zip.reader(name)) {
                        ServerConfigData data = SettingsHelper.getGson().fromJson(reader, ServerConfigData.class);
                        if (data == null || !id.equals(data.uuid) || data.name == null)
                            throw new IOException("Invalid server configuration or UUID");
                        // Validate network metadata without connecting or mutating a live server.
                        data.getConnectionAddresses();
                        servers.put(id, data);
                    }
                } else if (selected.contains("interface")&&name.startsWith(BACKUP_PREF_VALUES_PREFIX)) {
                    String leaf = name.substring(BACKUP_PREF_VALUES_PREFIX.length());
                    if (!safeLeaf(leaf) || !leaf.startsWith(ListWithCustomSetting.FILENAME_PREFIX))
                        throw new IOException("Invalid custom preference filename");
                    File staged = new File(staging, "asset-" + leaf);
                    zip.copy(name, staged, Long.MAX_VALUE);
                    assets.put(leaf, staged);
                } else if(selected.contains("identity")&&"identity/identity-v2.sqlite".equals(name)) {
                    if(identityArchive!=null)throw new IOException("Duplicate identity archive payload");
                    identityArchive=new File(staging,"identity-v2.sqlite");
                    zip.copy(name,identityArchive,2L*1024*1024*1024);
                    IdentityArchiveImport.validate(identityArchive);
                } else if((selected.contains("pvt")&&name.startsWith("history/private/server-"))
                        ||(selected.contains("public")&&(name.startsWith("history/public/server-")
                        ||name.startsWith("history/public-metadata/server-")))) {
                    String kind=name.startsWith("history/private/")?"private":
                            name.startsWith("history/public-metadata/")?"metadata":"public";
                    String prefix=kind.equals("private")?"history/private/server-":
                            kind.equals("metadata")?"history/public-metadata/server-":"history/public/server-";
                    String leaf=name.substring(prefix.length());
                    if(!leaf.endsWith(".db"))throw new IOException("Invalid history payload path");
                    UUID id=parseUuid(leaf.substring(0,leaf.length()-3));
                    Map<UUID,File> target=kind.equals("private")?privateHistories:
                            kind.equals("metadata")?publicMetadata:publicHistories;
                    if(target.containsKey(id))throw new IOException("Duplicate server history payload");
                    File staged=new File(staging,"history-"+kind+"-"+id+".db");
                    zip.copy(name,staged,Long.MAX_VALUE);
                    if(!kind.equals("metadata"))SQLiteMessageStorageApi.validateHistorySnapshot(staged);
                    else validatePublicMetadataSnapshot(staged);
                    target.put(id,staged);
                }
            }
            if (!servers.keySet().containsAll(certificates.keySet()))
                throw new IOException("Certificate exception store without corresponding server");
            // New archives store the order explicitly; older exports wrote server
            // entries in display order. Validate before changing live settings.
            if (selected.contains("servers")&&zip.has(BACKUP_SERVER_ORDER_PATH)) {
                try (Reader reader = zip.reader(BACKUP_SERVER_ORDER_PATH)) {
                    String[] ids = SettingsHelper.getGson().fromJson(reader, String[].class);
                    if (ids == null) throw new IOException("Invalid backup server order");
                    serverOrder = new ArrayList<>();
                    Set<UUID> ordered = new HashSet<>();
                    for (String id : ids) {
                        UUID uuid = parseUuid(id);
                        if (!ordered.add(uuid) || !servers.containsKey(uuid))
                            throw new IOException("Invalid backup server order");
                        serverOrder.add(uuid);
                    }
                    if (!ordered.equals(servers.keySet()))
                        throw new IOException("Incomplete backup server order");
                }
            } else {
                serverOrder = new ArrayList<>(servers.keySet());
            }
            // Legacy backups may lack a custom font. Fall back, never use another
            // installation's local bytes for the incoming font reference.
            if (fontLeaf != null && !assets.containsKey(fontLeaf))
                preferences.remove(ChatSettings.PREF_FONT);
            Set<UUID> historyServers=new HashSet<>();
            historyServers.addAll(privateHistories.keySet());historyServers.addAll(publicHistories.keySet());
            historyServers.addAll(publicMetadata.keySet());
            if(selected.contains("servers")) {
                Set<UUID> known=new HashSet<>(servers.keySet());
                for(ServerConfigData local:ServerConfigManager.getInstance(context).getServers())known.add(local.uuid);
                if(!known.containsAll(historyServers))throw new IOException("History references a missing server UUID");
            }
        }

        long stagedBytes() { return stagedHistoryBytes(this)+(identityArchive==null?0:identityArchive.length()); }
        int stagedEntryCount() { return privateHistories.size()+publicHistories.size()+publicMetadata.size()
                +certificates.size()+assets.size()+(identityArchive==null?0:1); }

        private static void validatePublicMetadataSnapshot(File file) throws IOException {
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor version=db.rawQuery("PRAGMA user_version",null);
                android.database.Cursor integrity=db.rawQuery("PRAGMA quick_check",null)) {
                if(!version.moveToFirst()||version.getInt(0)!=2||!integrity.moveToFirst()
                        ||!"ok".equalsIgnoreCase(integrity.getString(0))||integrity.moveToNext())
                    throw new IOException("Invalid channel metadata snapshot");
                try(android.database.Cursor table=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='channel_data'",null)) {
                    if(!table.moveToFirst())throw new IOException("Missing channel metadata table");
                }
            } catch(android.database.SQLException error){throw new IOException("Cannot validate channel metadata snapshot",error);}
        }

        private static JsonObject readNumberTypes(BackupArchive zip,String path) throws IOException {
            if(!zip.has(path))return new JsonObject();
            try(Reader reader=zip.reader(path)) {
                JsonObject result=SettingsHelper.getGson().fromJson(reader,JsonObject.class);
                if(result==null)throw new IOException("Invalid preference number types");
                return result;
            }
        }

        @Override public void close() {
            FilePersistence.cleanupTree(staging);
        }
    }

    private static UUID parseUuid(String value) throws IOException {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equals(value)) throw new IllegalArgumentException();
            return id;
        } catch (RuntimeException error) {
            throw new IOException("Invalid backup UUID", error);
        }
    }

    private static boolean safeLeaf(String value) {
        return !value.isEmpty() && !value.equals(".") && !value.equals("..")
                && value.indexOf('/') < 0 && value.indexOf((char) 92) < 0
                && value.indexOf((char) 0) < 0;
    }

    private static byte[] jsonBytes(Object value) {
        return SettingsHelper.getGson().toJson(value).getBytes(StandardCharsets.UTF_8);
    }

    static InputStream jsonStream(Object value) {
        return new ByteArrayInputStream(jsonBytes(value));
    }

    static BufferedReader openAtomicReader(File file) throws IOException {
        return new BufferedReader(new InputStreamReader(new AtomicFile(file).openRead(),StandardCharsets.UTF_8));
    }

    static boolean persistJson(Context context,String name,Object value,String tag) {
        try {
            writeJson(new File(context.getFilesDir(),name),value);
            return true;
        }catch(IOException|RuntimeException error) {
            Log.w(tag,"Unable to save settings",error);
            return false;
        }
    }

    static void writeJson(File target, Object value) throws IOException {
        writeAtomic(target, jsonBytes(value));
    }

    private static Map<String,Map<String,Object>> exportPreferences(Context context,
            BackupPersistenceCatalog catalog,Set<String> selected) throws IOException {
        Map<String,Map<String,Object>> result=new LinkedHashMap<>();
        for(String category:selected)result.put(category,new LinkedHashMap<>());
        for(Map.Entry<String,?> entry:DefaultPreferences.get(context).getAll().entrySet()) {
            String category=catalog.category(entry.getKey());
            if(category==null||!selected.contains(category))continue;
            Object value=entry.getValue();
            if(value instanceof String||value instanceof Boolean||value instanceof Integer
                    ||value instanceof Long||value instanceof Float) {
                result.get(category).put(entry.getKey(),value);
            } else if(value instanceof Set) {
                Set<String> copy=new HashSet<>();
                for(Object item:(Set<?>)value) {
                    if(!(item instanceof String))throw new IOException("Invalid preference set type");
                    copy.add((String)item);
                }
                result.get(category).put(entry.getKey(),copy);
            }
        }
        return result;
    }

    static Map<String,Object> preparePreferences(Context context, Reader reader, JsonObject numberTypes)
            throws IOException {
        JsonObject object = SettingsHelper.getGson().fromJson(reader, JsonObject.class);
        if (object == null) throw new IOException("Invalid backup preferences");
        Map<String,?> existing = DefaultPreferences.get(context).getAll();
        Map<String,Object> values = new LinkedHashMap<>();
        for (Map.Entry<String,JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            Class<?> expected = SettingsHelper.preferenceType(key);
            JsonElement element = entry.getValue();
            if (element.isJsonArray()) {
                Set<String> items = new HashSet<>();
                for (JsonElement child : element.getAsJsonArray()) {
                    if (!child.isJsonPrimitive() || !child.getAsJsonPrimitive().isString())
                        throw new IOException("Invalid string set: " + key);
                    items.add(child.getAsString());
                }
                values.put(key, items);
            } else if (element.isJsonPrimitive()) {
                JsonPrimitive p = element.getAsJsonPrimitive();
                if (p.isBoolean()) values.put(key, p.getAsBoolean());
                else if (p.isString()) values.put(key, p.getAsString());
                else if (p.isNumber()) {
                    try {
                        BigDecimal n = p.getAsBigDecimal();
                        String type;
                        if (numberTypes.has(key)) {
                            JsonElement declared = numberTypes.get(key);
                            if (!declared.isJsonPrimitive() || !declared.getAsJsonPrimitive().isString())
                                throw new IllegalArgumentException("Invalid numeric type");
                            type = declared.getAsString();
                        } else {
                            Class<?> number = expected;
                            if (number == null && existing.get(key) instanceof Number)
                                number = existing.get(key).getClass();
                            if (number == Float.class || number == Double.class) type = "float";
                            else if (number == Long.class) type = "long";
                            else if (number == Integer.class) type = "int";
                            else if (n.stripTrailingZeros().scale() > 0) type = "float";
                            else type = n.compareTo(BigDecimal.valueOf(Integer.MIN_VALUE)) < 0
                                    || n.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0 ? "long" : "int";
                        }
                        switch (type) {
                            case "int": values.put(key, n.intValueExact()); break;
                            case "long": values.put(key, n.longValueExact()); break;
                            case "float":
                                float v = n.floatValue();
                                if (!Float.isFinite(v)) throw new IllegalArgumentException("Invalid float");
                                values.put(key, v); break;
                            default: throw new IllegalArgumentException("Unknown numeric type");
                        }
                    } catch (RuntimeException error) {
                        throw new IOException("Invalid numeric preference: " + key, error);
                    }
                }
            } else throw new IOException("Invalid preference: " + key);

            // Generated settings supply their declared defaults. Their
            // String[] getters actually read a serialized String, and long
            // getters accept legacy ints. Unknown keys remain portable.
            Object value = values.get(key);
            if (expected == Long.class && value instanceof Integer) {
                values.put(key, ((Integer) value).longValue());
            } else if (expected != null && !expected.isInstance(value)
                    && !(expected == String[].class && value instanceof String)) {
                throw new IOException("Incorrect preference type: " + key);
            }
        }
        // A type declaration must correspond to an actual number, not stale metadata.
        for (String key : numberTypes.keySet())
            if (!(values.get(key) instanceof Number))
                throw new IOException("Orphan preference number type: " + key);
        return values;
    }

    @SuppressLint("ApplySharedPref")
    @SuppressWarnings("unchecked")
    private static void applyPreferences(Context context, Map<String,Object> values) throws IOException {
        SharedPreferences current = DefaultPreferences.get(context);
        SharedPreferences.Editor prefs = current.edit();
        // Legacy archives have no category manifest. Treat only the keys and
        // files actually present as restore instructions; absence is not a
        // deletion request and therefore cannot erase local categories.
        for (Map.Entry<String,Object> entry : values.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Boolean) prefs.putBoolean(key,(Boolean)value);
            else if (value instanceof String) prefs.putString(key,(String)value);
            else if (value instanceof Integer) prefs.putInt(key,(Integer)value);
            else if (value instanceof Long) prefs.putLong(key,(Long)value);
            else if (value instanceof Float) prefs.putFloat(key,(Float)value);
            else if (value instanceof Set) prefs.putStringSet(key,(Set<String>)value);
            else throw new IOException("Unsupported prepared preference");
        }
        if (!prefs.commit()) throw new IOException("Unable to persist restored preferences");
    }

}
