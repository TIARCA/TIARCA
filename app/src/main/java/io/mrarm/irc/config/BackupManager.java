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
import net.lingala.zip4j.exception.ZipException;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Collections;
import android.util.AtomicFile;
import android.database.sqlite.SQLiteDatabase;
import android.database.Cursor;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringWriter;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.lua.LuaScriptStore;
import io.mrarm.irc.lua.LuaScriptDispatcher;
import io.mrarm.irc.setting.ListWithCustomSetting;
import io.mrarm.irc.util.theme.ThemeBackup;
import io.mrarm.irc.util.theme.ThemeManager;
import io.mrarm.irc.util.theme.UserPresetStore;

public class BackupManager {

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
    private static final String NOTIFICATION_COUNT_DB_PATH = "notification-count.db";
    private static final String BACKUP_USER_PRESETS_PATH = "user_presets.json";

    public static synchronized void createBackup(Context context, File file, String password) throws IOException {
        // Stage in the destination directory: a failed export must not replace
        // a previously valid backup, and the final rename stays on one filesystem.
        File staging = Files.createTempDirectory(file.getAbsoluteFile().getParentFile().toPath(),
                ".tiarca-backup-").toFile();
        File candidate = new File(staging, "backup.zip");
        try {
            writeBackup(context, candidate, password);
            try (FileOutputStream output = new FileOutputStream(candidate, true)) {
                output.getFD().sync();
            }
            replaceFile(candidate, file);
        } finally {
            if (candidate.exists()) candidate.delete();
            staging.delete();
        }
    }

    private static void writeBackup(Context context, File file, String password) throws IOException {
        try (ZipFile zipFile = new ZipFile(file,
                password == null ? null : password.toCharArray())) {
            Log.d("BackupManager", "createBackup: " + file.getAbsolutePath());
            ZipParameters params = new ZipParameters();
            params.setCompressionMethod(CompressionMethod.DEFLATE);
            params.setCompressionLevel(CompressionLevel.NORMAL);
            if (password != null) {
                params.setEncryptFiles(true);
                params.setEncryptionMethod(EncryptionMethod.AES);
                params.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
            }

            Map<String, Object> values = exportPreferences(context);
            params.setFileNameInZip(BACKUP_PREFERENCES_PATH);
            zipFile.addStream(jsonStream(values), params);
            // JSON numbers alone cannot distinguish a small long from an int
            // or an integral float. The optional sidecar is ignored by old readers.
            Map<String, String> numberTypes = new HashMap<>();
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Long) numberTypes.put(entry.getKey(), "long");
                else if (value instanceof Float) numberTypes.put(entry.getKey(), "float");
                else if (value instanceof Integer) numberTypes.put(entry.getKey(), "int");
            }
            params.setFileNameInZip(BACKUP_PREF_NUMBER_TYPES);
            zipFile.addStream(jsonStream(numberTypes), params);

            for (File f : SettingsHelper.getInstance(context).getCustomFiles()) {
                params.setFileNameInZip(BACKUP_PREF_VALUES_PREFIX + f.getName());
                zipFile.addFile(f, params);
            }

            StringWriter writer;

            ServerConfigManager configManager = ServerConfigManager.getInstance(context);
            List<ServerConfigData> servers = configManager.getServers();
            List<String> serverOrder = new ArrayList<>();
            for (ServerConfigData data : servers) {
                serverOrder.add(data.uuid.toString());
                writer = new StringWriter();
                SettingsHelper.getGson().toJson(data, writer);
                params.setFileNameInZip(BACKUP_SERVER_PREFIX + data.uuid + BACKUP_SERVER_SUFFIX);
                zipFile.addStream(new ByteArrayInputStream(writer.toString().getBytes(StandardCharsets.UTF_8)), params);
                File sslCertsFile = configManager.getServerSSLCertsFile(data.uuid);
                synchronized (ServerCertificateManager.get(sslCertsFile)) {
                    if (hasCommittedFile(sslCertsFile)) {
                        params.setFileNameInZip(BACKUP_SERVER_CERTS_PREFIX + data.uuid + BACKUP_SERVER_CERTS_SUFFIX);
                        try (InputStream input = new AtomicFile(sslCertsFile).openRead()) {
                            zipFile.addStream(input, params);
                        }
                    }
                }
            }

            params.setFileNameInZip(BACKUP_SERVER_ORDER_PATH);
            zipFile.addStream(jsonStream(serverOrder), params);

            writer = new StringWriter();
            NotificationRuleManager.saveUserRuleSettings(context, writer);
            params.setFileNameInZip(BACKUP_NOTIFICATION_RULES_PATH);
            zipFile.addStream(new ByteArrayInputStream(writer.toString().getBytes(StandardCharsets.UTF_8)), params);

            writer = new StringWriter();
            CommandAliasManager.getInstance(context).saveUserSettings(writer);
            params.setFileNameInZip(BACKUP_COMMAND_ALIASES_PATH);
            zipFile.addStream(new ByteArrayInputStream(writer.toString().getBytes(StandardCharsets.UTF_8)), params);

            NotificationCountStorage countStorage = NotificationCountStorage.getInstance(context);
            countStorage.open();
            countStorage.close();
            try {
                File countDbFile = NotificationCountStorage.getFile(context);
                if (countDbFile.exists()) {
                    params.setFileNameInZip(NOTIFICATION_COUNT_DB_PATH);
                    zipFile.addFile(countDbFile, params);
                }
            } finally {
                countStorage.open();
            }

            ThemeManager themeManager = ThemeManager.getInstance(context);
            ThemeBackup.export(context, themeManager, zipFile, params);

            params.setFileNameInZip(BACKUP_USER_PRESETS_PATH);
            String[] importedPresetIds = UserPresetStore.snapshotMarkedPresetIds(context)
                    .toArray(new String[0]);
            zipFile.addStream(new ByteArrayInputStream(
                    SettingsHelper.getGson().toJson(importedPresetIds).getBytes(StandardCharsets.UTF_8)), params);
            // User-imported Lua sources are backed up, but activation and
            // send permissions are ALWAYS excluded and must be granted again.
            LuaScriptStore.get(context).exportToBackup(zipFile, params);
        } catch (ZipException e) {
            throw new IOException(e);
        }
    }

    public static boolean verifyBackupFile(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            FileHeader preferences = zipFile.getFileHeader(BACKUP_PREFERENCES_PATH);
            FileHeader notificationRules = zipFile.getFileHeader(BACKUP_NOTIFICATION_RULES_PATH);
            FileHeader commandAliases = zipFile.getFileHeader(BACKUP_COMMAND_ALIASES_PATH);
            return preferences != null && notificationRules != null && commandAliases != null;
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean isBackupPasswordProtected(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            FileHeader preferences = zipFile.getFileHeader(BACKUP_PREFERENCES_PATH);
            return preferences != null && preferences.isEncrypted();
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    /** Parse/stage portable sections before disconnecting or changing live data.
     * Individual file commits are atomic, not a transaction over the entire app. */
    public static synchronized void restoreBackup(Context context, File file, String password) throws IOException {
        try (ZipFile zipFile = new ZipFile(file, password == null ? null : password.toCharArray());
             PreparedBackup prepared = PreparedBackup.read(context, zipFile);
             ThemeBackup presetRestore = ThemeBackup.prepare(context, zipFile)) {
            LuaScriptStore luaStore = LuaScriptStore.get(context);
            LuaScriptStore.PreparedRestore luaRestore = luaStore.prepareRestore(zipFile);

            try (RestoreSafety.Session session = RestoreSafety.begin(context)) {
                ThemeManager themeManager = ThemeManager.getInstance(context);
                themeManager.beginBackupRestore();
                try {
                    ServerConnectionManager.getInstance(context).disconnectAndRemoveAllConnections(true);
                    ServerConfigManager manager = ServerConfigManager.getInstance(context);
                    List<ServerConfigData> oldServers = manager.getServers();
                    List<File> oldAssets = SettingsHelper.getInstance(context).getCustomFiles();

                    for (Map.Entry<String, File> entry : prepared.assets.entrySet()) {
                        File directory = ListWithCustomSetting.getCustomFilesDir(context);
                        if (!directory.isDirectory()) throw new IOException("Custom preferences directory unavailable");
                        replaceFile(entry.getValue(), new File(directory, entry.getKey()));
                    }
                    applyPreferences(context, prepared.preferences);

                    for (ServerConfigData data : prepared.servers.values()) {
                        data.migrateLegacyProperties(ChatSettings.shouldHideJoinPartMessages());
                        manager.saveServer(data);
                        ServerCertificateManager helper = ServerCertificateManager.get(context, data.uuid);
                        File cert = prepared.certificates.get(data.uuid);
                        if (cert == null) helper.resetForRestore();
                        else {
                            try (InputStream input = new FileInputStream(cert)) {
                                helper.restoreKeyStore(input);
                            } catch (GeneralSecurityException error) {
                                throw new IOException("Unable to restore certificate exception store", error);
                            }
                        }
                    }

                    if (!NotificationRuleManager.restoreUserRuleSettings(context, prepared.rules))
                        throw new IOException("Unable to save restored notification rules");
                    CommandAliasManager aliasManager = CommandAliasManager.getInstance(context);
                    if (!aliasManager.restoreUserSettings(prepared.aliases))
                        throw new IOException("Unable to save restored command aliases");

                    luaStore.restorePrepared(zipFile, luaRestore);
                    LuaScriptDispatcher.get(context).reload();
                    presetRestore.install(themeManager);
                    if (!UserPresetStore.replaceMarkedPresetIds(context, prepared.presetIds)
                            || !UserPresetStore.snapshotMarkedPresetIds(context).equals(prepared.presetIds))
                        throw new IOException("Unable to restore preset registry");

                    // Keep omitted servers and their histories until replacements
                    // have been saved. Removing a server also queues counter removal.
                    for (ServerConfigData old : oldServers)
                        if (!prepared.servers.containsKey(old.uuid)) manager.deleteServerForRestore(old);
                    manager.applyAndPersistServerOrder(prepared.serverOrder);

                    NotificationCountStorage storage = NotificationCountStorage.getInstance(context);
                    storage.close();
                    try {
                        File target = NotificationCountStorage.getFile(context);
                        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
                            File sidecar = new File(target.getPath() + suffix);
                            if (sidecar.exists() && !sidecar.delete())
                                throw new IOException("Unable to clear old notification database sidecar");
                        }
                        // Replace the closed database without unlinking the old main file.
                        replaceFile(prepared.counts, target);
                    } finally {
                        storage.open();
                    }

                    // Derived data is intentionally local-only. Clear it last.
                    if (!io.mrarm.irc.identity.IdentityArchive.get(context).clear())
                        throw new IOException("Unable to clear local identity archive");
                    clearLocalProtections(context);
                    for (ServerConfigData old : oldServers) {
                        if (prepared.servers.containsKey(old.uuid)) continue;
                        File directory = manager.getServerChatLogDir(old.uuid);
                        File[] files = directory.listFiles();
                        if (files != null) {
                            for (File child : files)
                                if (child.exists() && !child.delete())
                                    Log.w("BackupManager", "Unable to remove obsolete chat log");
                            if (!directory.delete()) Log.w("BackupManager", "Unable to remove obsolete chat log directory");
                        }
                    }
                    for (File old : oldAssets)
                        if (old != null && !prepared.assets.containsKey(old.getName()) && old.exists() && !old.delete())
                            Log.w("BackupManager", "Unable to remove obsolete custom preference file");
                } finally {
                    themeManager.endBackupRestore();
                }
                session.complete();
            }
        } catch (RuntimeException error) {
            throw new IOException("Unable to restore backup", error);
        }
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
        AtomicFile file = new AtomicFile(target);
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(data);
            out.getFD().sync();
            file.finishWrite(out);
            out = null;
            if (!java.util.Arrays.equals(data, file.readFully()))
                throw new IOException("Atomic replacement verification failed");
        } catch (IOException | RuntimeException error) {
            if (out != null) file.failWrite(out);
            throw error;
        }
    }

    private static final class PreparedBackup implements AutoCloseable {
        final File staging;
        Map<String, Object> preferences;
        NotificationRuleManager.UserRuleSettings rules;
        List<CommandAliasManager.CommandAlias> aliases;
        final Map<UUID, ServerConfigData> servers = new LinkedHashMap<>();
        List<UUID> serverOrder;
        final Map<UUID, File> certificates = new LinkedHashMap<>();
        final Map<String, File> assets = new LinkedHashMap<>();
        Set<String> presetIds = Collections.emptySet();
        final File counts;

        private PreparedBackup(Context context) throws IOException {
            staging = Files.createTempDirectory(context.getFilesDir().toPath(), "backup-restore-").toFile();
            counts = new File(staging, "counts.db");
        }

        static PreparedBackup read(Context context, ZipFile zip) throws IOException {
            PreparedBackup result = new PreparedBackup(context);
            try {
                result.prepare(context, zip);
                return result;
            } catch (IOException | RuntimeException error) {
                result.close();
                throw error;
            }
        }

        private void prepare(Context context, ZipFile zip) throws IOException {
            Set<String> seen = new HashSet<>();
            for (FileHeader header : zip.getFileHeaders()) {
                if (!header.isDirectory() && !seen.add(header.getFileName()))
                    throw new IOException("Duplicate backup entry");
            }
            JsonObject numberTypes = new JsonObject();
            if (zip.getFileHeader(BACKUP_PREF_NUMBER_TYPES) != null) {
                try (Reader reader = openReader(zip, BACKUP_PREF_NUMBER_TYPES)) {
                    numberTypes = SettingsHelper.getGson().fromJson(reader, JsonObject.class);
                    if (numberTypes == null) throw new IOException("Invalid preference number types");
                }
            }
            try (Reader reader = openReader(zip, BACKUP_PREFERENCES_PATH)) {
                preferences = preparePreferences(context, reader, numberTypes);
            }
            try (Reader reader = openReader(zip, BACKUP_NOTIFICATION_RULES_PATH)) {
                rules = NotificationRuleManager.prepareUserRuleSettings(reader);
            }
            try (Reader reader = openReader(zip, BACKUP_COMMAND_ALIASES_PATH)) {
                aliases = CommandAliasManager.prepareUserSettings(reader);
            }
            if (zip.getFileHeader(BACKUP_USER_PRESETS_PATH) != null) {
                try (Reader reader = openReader(zip, BACKUP_USER_PRESETS_PATH)) {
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
            File incomingCounts = new File(staging, "incoming-counts.db");
            for (FileHeader header : zip.getFileHeaders()) {
                if (header.isDirectory()) continue;
                String name = header.getFileName();
                if (name.startsWith(BACKUP_SERVER_CERTS_PREFIX) && name.endsWith(BACKUP_SERVER_CERTS_SUFFIX)) {
                    UUID id = parseUuid(name.substring(BACKUP_SERVER_CERTS_PREFIX.length(),
                            name.length() - BACKUP_SERVER_CERTS_SUFFIX.length()));
                    File staged = new File(staging, "cert-" + id);
                    copyEntry(zip, header, staged);
                    try (InputStream input = new FileInputStream(staged)) {
                        java.security.KeyStore store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
                        store.load(input, null);
                    } catch (GeneralSecurityException error) {
                        throw new IOException("Invalid certificate exception store", error);
                    }
                    certificates.put(id, staged);
                } else if (name.startsWith(BACKUP_SERVER_PREFIX) && name.endsWith(BACKUP_SERVER_SUFFIX)) {
                    UUID id = parseUuid(name.substring(BACKUP_SERVER_PREFIX.length(),
                            name.length() - BACKUP_SERVER_SUFFIX.length()));
                    try (Reader reader = openReader(zip, name)) {
                        ServerConfigData data = SettingsHelper.getGson().fromJson(reader, ServerConfigData.class);
                        if (data == null || !id.equals(data.uuid) || data.name == null)
                            throw new IOException("Invalid server configuration or UUID");
                        // Validate network metadata without connecting or mutating a live server.
                        data.getConnectionAddresses();
                        servers.put(id, data);
                    }
                } else if (name.startsWith(BACKUP_PREF_VALUES_PREFIX)) {
                    String leaf = name.substring(BACKUP_PREF_VALUES_PREFIX.length());
                    if (!safeLeaf(leaf) || !leaf.startsWith(ListWithCustomSetting.FILENAME_PREFIX))
                        throw new IOException("Invalid custom preference filename");
                    File staged = new File(staging, "asset-" + leaf);
                    copyEntry(zip, header, staged);
                    assets.put(leaf, staged);
                } else if (NOTIFICATION_COUNT_DB_PATH.equals(name)) {
                    copyEntry(zip, header, incomingCounts);
                }
            }
            if (!servers.keySet().containsAll(certificates.keySet()))
                throw new IOException("Certificate exception store without corresponding server");
            // New archives store the order explicitly; older exports wrote server
            // entries in display order. Validate before changing live settings.
            if (zip.getFileHeader(BACKUP_SERVER_ORDER_PATH) != null) {
                try (Reader reader = openReader(zip, BACKUP_SERVER_ORDER_PATH)) {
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
            prepareCounts(incomingCounts, counts);
        }

        @Override public void close() {
            File[] files = staging.listFiles();
            if (files != null) for (File child : files)
                if (child.exists() && !child.delete()) Log.w("BackupManager", "Unable to remove restore staging file");
            if (!staging.delete()) Log.w("BackupManager", "Unable to remove restore staging directory");
        }
    }

    private static Reader openReader(ZipFile zip, String name) throws IOException {
        FileHeader header = zip.getFileHeader(name);
        if (header == null || header.isDirectory()) throw new IOException("Missing backup section: " + name);
        return new BufferedReader(new InputStreamReader(zip.getInputStream(header),
                StandardCharsets.UTF_8.newDecoder()));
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

    private static void copyEntry(ZipFile zip, FileHeader header, File target) throws IOException {
        long count = 0;
        try (InputStream input = zip.getInputStream(header);
             FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = input.read(buffer)) != -1) {
                count += n;
                if (count > header.getUncompressedSize()) throw new IOException("Incorrect backup entry size");
                output.write(buffer, 0, n);
            }
            if (count != header.getUncompressedSize()) throw new IOException("Incomplete backup entry");
            output.getFD().sync();
        }
    }

    static void prepareCounts(File incoming, File counts) throws IOException {
        // Copy data into a fresh known schema, never publish imported triggers,
        // views or extra tables. Missing legacy counters intentionally reset.
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(counts, null)) {
            db.disableWriteAheadLogging();
            try (Cursor mode = db.rawQuery("PRAGMA journal_mode=DELETE", null)) { mode.moveToFirst(); }
            NotificationCountStorage.initializeSchema(db);
            if (!incoming.exists()) return;
            try (SQLiteDatabase source = SQLiteDatabase.openDatabase(incoming.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY)) {
                try (Cursor check = source.rawQuery("PRAGMA quick_check", null)) {
                    if (!check.moveToFirst() || !"ok".equalsIgnoreCase(check.getString(0)) || check.moveToNext())
                        throw new IOException("Corrupt notification database");
                }
                if (source.getVersion() > 2) throw new IOException("Unsupported notification database version");
                if (source.getVersion() < 2) return;
                db.beginTransaction();
                // Retain the first historical row for each conversation, as the
                // live schema migration does. Never add duplicate counters together.
                try (Cursor rows = source.rawQuery("SELECT server, channel, count, firstMessageId FROM notification_count ORDER BY rowid", null)) {
                    while (rows.moveToNext()) {
                        if (rows.getType(0) != Cursor.FIELD_TYPE_STRING
                                || rows.getType(1) != Cursor.FIELD_TYPE_STRING
                                || rows.getType(2) != Cursor.FIELD_TYPE_INTEGER
                                || rows.getLong(2) < 0
                                || (rows.getType(3) != Cursor.FIELD_TYPE_NULL
                                && rows.getType(3) != Cursor.FIELD_TYPE_STRING))
                            throw new IOException("Invalid notification counter row");
                        parseUuid(rows.getString(0));
                        db.execSQL(NotificationCountStorage.INSERT_COUNTER,
                                new Object[]{rows.getString(0), rows.getString(1), rows.getLong(2), rows.getString(3)});
                    }
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            }
        } catch (android.database.sqlite.SQLiteException error) {
            throw new IOException("Invalid notification database", error);
        }
    }

    private static InputStream jsonStream(Object value) {
        return new ByteArrayInputStream(SettingsHelper.getGson().toJson(value).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean localPreference(String key) {
        return key.startsWith(io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX)
                || key.startsWith(io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX);
    }

    private static Map<String,Object> exportPreferences(Context context) {
        Map<String,Object> values = new HashMap<>(DefaultPreferences.get(context).getAll());
        values.keySet().removeIf(BackupManager::localPreference);
        return values;
    }

    static Map<String,Object> preparePreferences(Context context, Reader reader, JsonObject numberTypes)
            throws IOException {
        JsonObject object = SettingsHelper.getGson().fromJson(reader, JsonObject.class);
        if (object == null) throw new IOException("Invalid backup preferences");
        Map<String,?> existing = DefaultPreferences.get(context).getAll();
        Map<String,Object> values = new LinkedHashMap<>();
        for (Map.Entry<String,JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            if (localPreference(key)) continue;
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
                            Object expected = SettingsHelper.getDefaultValue(key);
                            if (!(expected instanceof Number)) expected = existing.get(key);
                            if (expected instanceof Float || expected instanceof Double) type = "float";
                            else if (expected instanceof Long) type = "long";
                            else if (expected instanceof Integer) type = "int";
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
            Object expected = SettingsHelper.getDefaultValue(key);
            Object value = values.get(key);
            boolean compatible = expected == null
                    || expected.getClass().isInstance(value)
                    || (expected instanceof String[] && value instanceof String)
                    || (expected instanceof Long && value instanceof Integer);
            if (!compatible) throw new IOException("Incorrect preference type: " + key);
        }
        // A type declaration must correspond to an actual number, not stale metadata.
        for (String key : numberTypes.keySet())
            if (!localPreference(key) && !(values.get(key) instanceof Number))
                throw new IOException("Orphan preference number type: " + key);
        return values;
    }

    @SuppressLint("ApplySharedPref")
    @SuppressWarnings("unchecked")
    private static void applyPreferences(Context context, Map<String,Object> values) throws IOException {
        SharedPreferences current = DefaultPreferences.get(context);
        SharedPreferences.Editor prefs = current.edit();
        // Keep local protection references intact until the final local-data phase.
        for (String key : current.getAll().keySet())
            if (!localPreference(key)) prefs.remove(key);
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

    @SuppressLint("ApplySharedPref")
    private static void clearLocalProtections(Context context) throws IOException {
        SharedPreferences current = DefaultPreferences.get(context);
        SharedPreferences.Editor editor = current.edit();
        for (String key : current.getAll().keySet())
            if (localPreference(key)) editor.remove(key);
        if (!editor.commit()) throw new IOException("Unable to clear local history protections");
    }
}
