package io.mrarm.irc.lua;
import static io.mrarm.irc.lua.LuaModerationPolicy.v4Script;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.AtomicFile;

import net.lingala.zip4j.ZipFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import io.mrarm.irc.util.FilePersistence;
import io.mrarm.irc.util.BackupArchive;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;

/** Private bounded script store; execution only in isolated service. */
public final class LuaScriptStore {
    public static final int MAX_SCRIPTS = 8;
    public static final int MAX_SOURCE_BYTES = 128 * 1024;
    public static final int MAX_NETWORKS_PER_SCRIPT = 16;

    // 4 KiB covers 16 UUIDs and escaped names/errors.
    static final int MAX_INDEX_BYTES = MAX_SCRIPTS * 4096;
    private static final int MAX_ERROR_CHARS = 240;

    private static final String BACKUP_INDEX = "lua_scripts/index.json";
    private static LuaScriptStore instance;

    public static synchronized LuaScriptStore get(Context context) {
        if (instance == null)
            instance = new LuaScriptStore(context.getApplicationContext());
        return instance;
    }

    public static final class Script {
        public final String id;
        public final String name;
        public final String sha256;
        // Single network allowlist; normalize old JSON.
        public final List<String> serverIds;
        public final boolean enabled;
        public final boolean allowSend;
        public final boolean allowUserInfo;
        public final boolean allowModeration;
        public final boolean allowStorage;
        public final String error;
        private String approval=""; // Set before publishing the policy.

        Script(String id, String name, String hash, List<String> serverIds,
                       boolean enabled, boolean allowSend, boolean allowUserInfo,
                       boolean allowModeration, boolean allowStorage, String error) {
            this.id = id;
            this.name = name;
            this.sha256 = hash;
            this.serverIds = Collections.unmodifiableList(new ArrayList<>(serverIds));
            this.enabled = enabled;
            this.allowSend = allowSend;
            this.allowUserInfo = allowUserInfo;
            this.allowModeration = allowModeration;
            this.allowStorage = allowStorage;
            this.error = error;
        }

        String inboxKey(){return approval.isEmpty()?sha256:sha256+":"+approval;}

        boolean isEnabledOn(String networkId) {
            return enabled && networkId != null && serverIds.contains(networkId);
        }

        Script withoutApprovals() {
            // Network associations are portable configuration. Execution and
            // privileged capabilities are local consent and must be granted
            // again on the destination installation.
            return configured(serverIds,false,false,false,false,false,"");
        }

        Script configured(List<String> networks, boolean enabled, boolean allowSend,
                          boolean allowUserInfo, boolean allowModeration,
                          boolean allowStorage, String error) {
            Script next=new Script(id,name,sha256,networks,enabled,enabled&&allowSend,
                    enabled&&allowUserInfo,enabled&&allowModeration,enabled&&allowStorage,error);
            if(enabled)next.approval=UUID.randomUUID().toString();
            return next;
        }
    }

    private final Context context;
    private final File directory;
    private final File approvalMarker;
    // Exclude same-device approvals from Android Auto Backup.
    private final File previousDirectory;
    private final AtomicFile index;
    private final LuaScriptStorage storage;
    private final LuaAutoModStorage autoModStorage;
    private final ArrayList<Script> scripts = new ArrayList<>();
    private volatile List<Script> ingressPolicies=Collections.emptyList();

    private void publishPolicies(){ingressPolicies=Collections.unmodifiableList(new ArrayList<>(scripts));}
    List<Script> ingressPolicies(){return ingressPolicies;}
    Script ingressPolicy(String id){
        for(Script s:ingressPolicies)if(s.id.equals(id))return s;
        return null;
    }
    private final Map<String, String> ephemeralLogs = new HashMap<>();
    private final Map<String, Output> ephemeralOutputs = new HashMap<>();

    /** Local output, not IRC or backup state. */
    public static final class Output {
        public final String title;
        public final String body;
        public final boolean list;
        Output(String title, String body, boolean list) {
            this.title = title;
            this.body = body;
            this.list = list;
        }
    }

    private LuaScriptStore(Context context) {
        this.context = context;
        directory = new File(context.getFilesDir(), "lua_scripts");
        previousDirectory = new File(context.getNoBackupFilesDir(), "lua-restore-previous");
        try {
            recoverPreviousDirectory();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot recover Lua script directory", failure);
        }
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IllegalStateException("Cannot create private Lua script directory");
        index = new AtomicFile(new File(directory, "index.json"));
        storage = new LuaScriptStorage(directory);
        autoModStorage = new LuaAutoModStorage(context,directory,storage);
        approvalMarker = new File(context.getNoBackupFilesDir(), "lua_approvals_v1");
        load();
        for (Script script : scripts)
            pruneSources(script.id, currentSourceFile(script));
        if (!approvalMarker.exists()) {
            // Auto Backup lacks approval markers; require consent.
            ArrayList<Script> copies = new ArrayList<>();
            for (Script script : scripts)
                copies.add(script.withoutApprovals());
            scripts.clear();
            scripts.addAll(copies);
            try {
                save();
                if (!approvalMarker.createNewFile() && !approvalMarker.isFile())
                    throw new IOException("Cannot initialize Lua consent marker");
            } catch (IOException error) {
                throw new IllegalStateException("Cannot initialize Lua approvals", error);
            }
        }
        publishPolicies();
    }

    private void load() {
        try {
            // AtomicFile recovers legacy .bak.
            byte[] encoded = readIndex();
            JSONArray list = new JSONArray(new String(encoded, StandardCharsets.UTF_8));
            if (list.length() > MAX_SCRIPTS) throw new IOException("Too many Lua scripts");
            for (int i = 0; i < list.length(); i++) {
                JSONObject entry = list.getJSONObject(i);
                Script s = fromJson(entry);
                for (Script existing : scripts)
                    if (existing.id.equals(s.id)) throw new IOException("Duplicate Lua script ID");
                scripts.add(s);
            }
        } catch (IOException | JSONException | IllegalArgumentException error) {
            // Malformed metadata cannot enable scripts.
            scripts.clear();
        }
    }

    // Reject filename separators, controls and Unicode line breaks.
    static boolean validScriptName(String name) {
        if (name == null || name.isEmpty() || name.length() > 80 ||
                !name.toLowerCase(Locale.ROOT).endsWith(".lua") ||
                name.contains("/") || name.contains("\\")) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            int type = Character.getType(c);
            if (Character.isISOControl(c) ||
                    type == Character.LINE_SEPARATOR ||
                    type == Character.PARAGRAPH_SEPARATOR) return false;
        }
        return true;
    }

    private static Script fromJson(JSONObject obj) throws JSONException {
        String id = obj.getString("id");
        String hash = obj.getString("sha256");
        if (!LuaScriptStorage.validId(id) || !hash.matches("[a-f0-9]{64}"))
            throw new JSONException("Invalid Lua metadata");
        String name = obj.optString("name", "script.lua");
        if (!validScriptName(name))
            throw new JSONException("Invalid Lua filename");
        // Read legacy server field without losing same-device consent.
        ArrayList<String> servers = new ArrayList<>();
        JSONArray selected = obj.optJSONArray("servers");
        if (obj.has("servers") && selected == null)
            throw new JSONException("Malformed Lua network list");
        if (selected != null) {
            if (selected.length() > MAX_NETWORKS_PER_SCRIPT)
                throw new JSONException("Too many Lua network approvals");
            for (int i = 0; i < selected.length(); i++) {
                String network = selected.getString(i);
                if (!LuaScriptStorage.validId(network) || servers.contains(network))
                    throw new JSONException("Invalid or repeated Lua network UUID");
                servers.add(network);
            }
        } else {
            String legacy = obj.optString("server", "");
            if (!legacy.isEmpty()) {
                if (!LuaScriptStorage.validId(legacy)) throw new JSONException("Invalid Lua server UUID");
                servers.add(legacy);
            }
        }
        if (obj.optBoolean("enabled", false) && servers.isEmpty())
            throw new JSONException("Enabled Lua script has no approved network");
        Script script=new Script(id,name,hash,servers,obj.optBoolean("enabled",false),
                obj.optBoolean("send",false),obj.optBoolean("users",false),
                obj.optBoolean("moderation",false),obj.optBoolean("storage",false),
                boundedError(obj.optString("error","")));
        script.approval=obj.optString("approval","");
        if(!script.approval.isEmpty()&&!LuaScriptStorage.validId(script.approval))throw new JSONException("Invalid approval revision");
        return script;
    }

    private static JSONObject toJson(Script script) throws JSONException {
        JSONObject item = new JSONObject();
        item.put("id", script.id);
        item.put("name", script.name);
        item.put("sha256", script.sha256);
        JSONArray networks = new JSONArray();
        for (String network : script.serverIds) networks.put(network);
        item.put("servers", networks);
        item.put("enabled", script.enabled);
        if(!script.approval.isEmpty())item.put("approval",script.approval);
        item.put("send", script.allowSend);
        item.put("users", script.allowUserInfo);
        item.put("moderation", script.allowModeration);
        item.put("storage", script.allowStorage);
        item.put("error", script.error);
        return item;
    }

    private static String boundedError(String reason) {
        return reason.length() <= MAX_ERROR_CHARS ? reason
                : reason.substring(0, MAX_ERROR_CHARS);
    }

    private byte[] readIndex() throws IOException {
        try (InputStream input = index.openRead()) {
            return readBounded(input, MAX_INDEX_BYTES);
        }
    }

    private static byte[] encodeIndex(JSONArray array) throws IOException {
        byte[] bytes = array.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_INDEX_BYTES)
            throw new IOException("Lua index too large");
        return bytes;
    }

    private void save() throws IOException {
        writeIndex(index, scripts);
        publishPolicies();
    }

    private static void writeIndex(AtomicFile target, List<Script> entries) throws IOException {
        JSONArray array = new JSONArray();
        try {
            for (Script s : entries) array.put(toJson(s));
        } catch (JSONException error) {
            throw new IOException("Cannot encode Lua metadata", error);
        }
        FilePersistence.writeAtomic(target, encodeIndex(array));
    }

    private File sourceFile(String id) {
        if (!LuaScriptStorage.validId(id)) throw new IllegalArgumentException("Invalid Lua script ID");
        return new File(directory, id + ".lua");
    }

    static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (input == null) throw new IOException("No script input");
        return FilePersistence.readLimited(input, maxBytes, 1024, "Lua script is too large");
    }

    static String checkedSource(byte[] bytes) throws IOException {
        if (bytes.length == 0 || bytes.length > MAX_SOURCE_BYTES)
            throw new IOException("Lua script must be between 1 and " + MAX_SOURCE_BYTES + " bytes");
        String source;
        try {
            source = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            throw new IOException("Lua script must be UTF-8", error);
        }
        if (source.indexOf('\0') >= 0) throw new IOException("Lua source contains NUL");
        return source;
    }

    private static String hash(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder str = new StringBuilder(64);
            for (byte b : digest) str.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return str.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    public synchronized List<Script> list() {
        return new ArrayList<>(scripts);
    }

    public synchronized Script find(String id) {
        for (Script s : scripts) if (s.id.equals(id)) return s;
        return null;
    }

    public synchronized List<Script> enabledOn(String serverId) {
        ArrayList<Script> enabled = new ArrayList<>();
        for (Script s : scripts)
            if (s.isEnabledOn(serverId)) enabled.add(s);
        return enabled;
    }

    public synchronized boolean anyEnabled() {
        for (Script s : scripts) if (s.enabled) return true;
        return false;
    }

    public synchronized byte[] sourceBytes(Script script) throws IOException {
        try (InputStream input = new java.io.FileInputStream(currentSourceFile(script))) {
            byte[] bytes = readBounded(input, MAX_SOURCE_BYTES);
            checkedSource(bytes);
            if (!hash(bytes).equals(script.sha256))
                throw new IOException("Lua source checksum mismatch");
            return bytes;
        }
    }

    // Digest-staged source; atomic index is commit point.
    private File versionedSourceFile(Script script) {
        return new File(directory, script.id + "." + script.sha256 + ".lua");
    }

    private File currentSourceFile(Script script) {
        File versioned = versionedSourceFile(script);
        return versioned.isFile() ? versioned : sourceFile(script.id);
    }

    private void pruneSources(String id, File keep) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if ((name.equals(id + ".lua") ||
                    (name.startsWith(id + ".") && name.endsWith(".lua"))) &&
                    !file.equals(keep)) file.delete();
        }
    }

    private Script importData(String displayName, byte[] data, String suppliedId)
            throws IOException {
        checkedSource(data);
        if (!validScriptName(displayName))
            throw new IOException("Invalid .lua filename");
        if (scripts.size() >= MAX_SCRIPTS) throw new IOException("Maximum 8 scripts");
        String digest = hash(data);
        for (Script old : scripts)
            if (old.sha256.equals(digest)) throw new IOException("Script already imported");
        String id = suppliedId == null ? UUID.randomUUID().toString() : suppliedId;
        if (!LuaScriptStorage.validId(id) || find(id) != null) throw new IOException("Duplicate/invalid script ID");
        Script script = new Script(id, displayName, digest, Collections.emptyList(),
                false, false, false, false, false, "");
        FilePersistence.writeSynced(sourceFile(id),data);
        scripts.add(script);
        try {
            save();
        } catch (IOException error) {
            scripts.remove(script);
            sourceFile(id).delete();
            throw error;
        }
        return script;
    }

    static final class SourceDocument {
        final String name;
        final byte[] bytes;
        SourceDocument(String name, byte[] bytes) {
            this.name = name;
            this.bytes = bytes;
        }
    }

    SourceDocument readDocument(Uri uri) throws IOException {
        String display = null;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) display = cursor.getString(0);
        } catch (RuntimeException error) {
            throw new IOException("Cannot inspect selected document", error);
        }
        if (display == null) throw new IOException("Lua document has no filename");
        byte[] bytes;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            bytes = readBounded(input, MAX_SOURCE_BYTES);
        }
        if (!validScriptName(display)) throw new IOException("Invalid .lua filename");
        checkedSource(bytes);
        return new SourceDocument(display, bytes);
    }

    public Script importFromUri(Uri uri) throws IOException {
        // Read remote SAF off store lock.
        SourceDocument document = readDocument(uri);
        synchronized (this) {
            return importData(document.name, document.bytes, null);
        }
    }

    /** Confirmed replacement preserves storage UUID. */
    synchronized Script updateSource(Script expected, SourceDocument document) throws IOException {
        Script before = find(expected.id);
        if (before != expected) throw new IOException("Lua script changed; select it again");
        if (!validScriptName(document.name)) throw new IOException("Invalid .lua filename");
        checkedSource(document.bytes);
        String digest = hash(document.bytes);
        if (digest.equals(before.sha256)) return before;
        for (Script other : scripts)
            if (!other.id.equals(before.id) && other.sha256.equals(digest))
                throw new IOException("Script already imported");
        Script after = new Script(before.id, before.name, digest, before.serverIds,
                before.enabled, before.allowSend, before.allowUserInfo,
                before.allowModeration, before.allowStorage, "");
        File staged = versionedSourceFile(after);
        FilePersistence.writeSynced(staged, document.bytes);
        // Failed replace restores entry and leaves state/source intact.
        replace(before, after);
        ephemeralLogs.remove(before.id);
        ephemeralOutputs.remove(before.id);
        // Retain old sources until process restart for in-flight loads.
        return after;
    }

    public synchronized void enable(String id, List<String> selectedNetworks,
                                    boolean send, boolean users, boolean moderation,
                                    boolean stored) throws IOException {
        if (selectedNetworks == null || selectedNetworks.isEmpty() ||
                selectedNetworks.size() > MAX_NETWORKS_PER_SCRIPT)
            throw new IOException("Select 1–16 IRC networks for Lua");
        LinkedHashSet<String> selected = new LinkedHashSet<>(selectedNetworks);
        if (selected.size() != selectedNetworks.size())
            throw new IOException("Lua network selection contains duplicates");
        LinkedHashSet<String> configured = new LinkedHashSet<>();
        for (ServerConfigData server : ServerConfigManager.getInstance(context).getServers())
            if (server.uuid != null) configured.add(server.uuid.toString());
        for (String network : selected)
            if (!LuaScriptStorage.validId(network) || !configured.contains(network))
                throw new IOException("Selected Lua network is not configured");
        Script script = find(id);
        if (script == null) throw new IOException("Lua script not found");
        sourceBytes(script);
        replace(script, script.configured(new ArrayList<>(selected), true, send,
                users, moderation, stored, ""));
    }

    public synchronized void disable(String id) throws IOException {
        Script s = find(id);
        if (s != null) replace(s, s.configured(s.serverIds, false, false,
                false, false, false, s.error));
    }

    public synchronized void fail(String id, String message) {
        Script s = find(id);
        if (s == null) return;
        String reason = message == null ? "Lua failure" : message;
        reason = boundedError(reason);
        try {
            replace(s, s.configured(s.serverIds, false, false,
                    false, false, false, reason));
        } catch (IOException ignored) {
            // Disable execution even if persistence fails.
            int i = scripts.indexOf(s);
            if (i >= 0) scripts.set(i, s.configured(s.serverIds, false, false,
                    false, false, false, reason));
            publishPolicies();
        }
        // Alert only automatic disable.
        if (s.enabled) LuaFailureNotifications.post(context, s.id, s.name, reason);
    }

    private void replace(Script before, Script after) throws IOException {
        int i = scripts.indexOf(before);
        if (i < 0) throw new IOException("Lua script not found");
        scripts.set(i, after);
        try {
            save();
        } catch (IOException e) {
            scripts.set(i, before);
            throw e;
        }
    }

    /** Shared committed state across network VMs. */
    synchronized ArrayList<String> storageSnapshot(String id) throws IOException {
        Script script=find(id);
        if(script==null)return new ArrayList<>();
        return v4Script(script)
                ? storage.newSnapshot(autoModStorage.portable(id)).pairs()
                : autoModStorage.snapshot(id).pairs();
    }

    private Script requireStorage(String id,String server) throws IOException {
        Script script=find(id);
        if(script==null||!script.isEnabledOn(server)||!script.allowStorage)
            throw new IOException("Lua storage permission revoked");
        return script;
    }

    synchronized LuaScriptStorage.Snapshot storageRevision(String id,String server,String archiveWire,
                                                            long eventSeconds,boolean timer,String channel,String command,String account) throws IOException {
        Script script=requireStorage(id,server);
        return v4Script(script)
                ? autoModStorage.snapshot(id,server,archiveWire,eventSeconds,timer,channel,command,account)
                : autoModStorage.snapshot(id);
    }

    synchronized LuaScriptStorage.Snapshot prepareAutoModSamples(String id,String server,long revision,
                                                                 String channel,String description,boolean selective) throws IOException {
        Script script=requireStorage(id,server);
        if(!v4Script(script)||!script.allowUserInfo)
            throw new IOException("AutoMod sample permission revoked");
        return autoModStorage.prepareSamples(id,revision,channel,description,selective);
    }

    synchronized boolean commitStorage(String id,String server,long revision,List<String> actions,String source)
            throws IOException {
        Script script=requireStorage(id,server);
        return v4Script(script)
                ? autoModStorage.commit(id,revision,actions,source)
                : autoModStorage.applyBatch(id,revision,actions,source).version != revision;
    }
    // Only the audited script revisions opt into host-side scope filtering.
    synchronized boolean observationAllowed(Script script,String server,String channel,String event,String type) {
        if(!script.allowStorage)return true;
        try {
            String hash=script.sha256;
            if(("455d83fd538da40e91e65d7c29601130422fbaff54cac624c63c5145ee5e7902".equals(hash)||"2a53fce6adc48d84fbfe660ceb4e7e230dcf8452cf59a328b9cf65b447d02d56".equals(hash))&&v4Script(script)&&"message".equals(event))
                return "normal".equals(type)&&autoModStorage.observationAllowed(script.id,server,channel);
            if(("aa748208393e2dd61830559d66bf390df04ba45a090e751677927b3644e40100".equals(hash)||"0c7c2115bad825b75128203e9ecec561a1704297095bf5ba93714988fc6c401a".equals(hash))&&LuaScriptDispatcher.passiveObservation(event))
                return harvesterScope(autoModStorage.snapshot(script.id).value("h.cfg."+server),channel)
                        &&(!("message".equals(event)||"own_message".equals(event))||"normal".equals(type)||"notice".equals(type)||"me".equals(type));
        }catch(IOException|RuntimeException failure) {
            // Fail open; the callback reports storage/configuration errors.
        }
        return true;
    }

    static boolean harvesterScope(String raw,String channel) {
        if(raw==null)return false;
        if(!raw.startsWith("0;")&&!raw.startsWith("1;"))return true;
        boolean match=false;
        String selected=LuaAutoModConfig.lower(channel);
        for(String ch:raw.substring(2).split(",")){
            if(ch.isEmpty())continue;
            if(!LuaAutoModConfig.channel(ch))return true;
            match|=LuaAutoModConfig.lower(ch).equals(selected);
        }
        return raw.charAt(0)=='1'&&match;
    }

    synchronized void compactStorageFreedPages() {
        autoModStorage.compactFreedPages();
    }

    synchronized boolean hasBufferedAutoModSamples() {return autoModStorage.hasBufferedSamples();}

    synchronized long[] autoModStorageCounters() {return autoModStorage.performanceCounters();}

    synchronized void flushBufferedAutoModSamples() throws IOException {
        autoModStorage.flushBufferedSamples();
    }

    long storageDiskBytes() {
        return io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy.diskBytes(
                new File(autoModStorage.getDatabaseName()));
    }

    synchronized void retireInboxReceipt(String script,String source) {
        autoModStorage.retireInboxReceipt(script,source);
    }

    synchronized void clearReceiptsWhenInboxEmpty() {
        autoModStorage.clearReceiptsWhenInboxEmpty();
    }

    synchronized void acknowledgeInbox(String script,String source) throws IOException {
        autoModStorage.acknowledgeInbox(script,source);
    }

    synchronized boolean autoModInboxAcked(String script,String source) {
        return autoModStorage.inboxAcked(script,source);
    }

    public synchronized void recordOutput(String id, String title, String body,
                                           boolean list) {
        if (find(id) == null || title == null || body == null ||
                title.isEmpty() || title.length() > 96 ||
                body.length() > 512 ||
                title.indexOf('\0') >= 0 || title.indexOf('\n') >= 0 ||
                title.indexOf('\r') >= 0 || body.indexOf('\0') >= 0)
            return;
        ephemeralOutputs.put(id, new Output(title, body, list));
    }

    public synchronized Output latestOutput(String id) {
        return ephemeralOutputs.get(id);
    }

    public synchronized void recordLog(String id, String log) {
        if (find(id) != null)
            ephemeralLogs.put(id, log == null ? "" : log.substring(0, Math.min(400, log.length())));
    }

    public synchronized String recentLog(String id) {
        return ephemeralLogs.get(id);
    }

    public synchronized void remove(String id) throws IOException {
        Script s = find(id);
        if (s == null) return;
        int position = scripts.indexOf(s);
        scripts.remove(position);
        try {
            save();
        } catch (IOException error) {
            // Failed removal preserves on-disk approval; report failure.
            scripts.add(position, s);
            throw error;
        }
        pruneSources(id, null);
        ephemeralLogs.remove(id);
        ephemeralOutputs.remove(id);
        storage.delete(id);
        autoModStorage.remove(id);
    }

    public synchronized void clearAll() throws IOException {
        List<Script> previous = new ArrayList<>(scripts);
        scripts.clear();
        try {
            save();
        } catch (IOException error) {
            // Interrupted reset must not silently restore approvals.
            scripts.addAll(previous);
            throw error;
        }
        ephemeralLogs.clear();
        ephemeralOutputs.clear();
        for (Script script : previous) storage.delete(script.id);
        autoModStorage.clearAll();
        File[] files = directory.listFiles();
        if (files != null)
            for (File f : files)
                if (f.isFile() && (f.getName().endsWith(".lua") ||
                        f.getName().endsWith(".state.json"))) f.delete();
    }

    public synchronized void exportToBackup(BackupArchive.Writer zip) throws IOException {
        JSONArray manifest = new JSONArray();
        try {
            for (Script s : scripts) {
                // Backup restore always needs fresh consent.
                JSONObject data = toJson(s.withoutApprovals());
                manifest.put(data);
                zip.put("lua_scripts/" + s.id + ".lua",sourceBytes(s));
                if(v4Script(s)) {
                    storage.exportValues(zip,s.id,autoModStorage.portable(s.id));
                    exportAutoModTable(zip,s.id,"config",autoModStorage::exportConfig);
                    exportAutoModTable(zip,s.id,"stats",autoModStorage::exportStats);
                } else storage.exportValues(zip,s.id,autoModStorage.snapshot(s.id).copyValues());
            }
            zip.put(BACKUP_INDEX,encodeIndex(manifest));
        } catch (JSONException error) {
            throw new IOException(error);
        }
    }

    private interface AutoModExport {
        void write(String script, java.io.OutputStream out) throws IOException;
    }

    private void exportAutoModTable(BackupArchive.Writer zip, String script,
                                    String type, AutoModExport export) throws IOException {
        zip.write("lua_scripts/"+script+"."+type+".bin",out->export.write(script,out));
    }

    /** Validated replacement, no execution approval. */
    public static final class PreparedRestore implements AutoCloseable {
        private final File directory;
        private final List<Script> scripts = new ArrayList<>();
        private PreparedRestore(File directory) { this.directory = directory; }

        @Override public void close() {
            FilePersistence.cleanupTree(directory);
        }
    }

    public synchronized PreparedRestore prepareRestore(ZipFile zip) throws IOException {
        return prepareRestore(new BackupArchive(zip));
    }

    public synchronized PreparedRestore prepareRestore(BackupArchive zip) throws IOException {
        PreparedRestore prepared = new PreparedRestore(Files.createTempDirectory(
                context.getNoBackupFilesDir().toPath(), "lua-restore-stage-").toFile());
        try {
            stageRestore(zip, prepared);
            return prepared;
        } catch (IOException | RuntimeException error) {
            prepared.close();
            throw error;
        }
    }

    private void stageRestore(BackupArchive zip, PreparedRestore prepared) throws IOException {
        File staged = prepared.directory;
        LuaScriptStorage stagedStorage = new LuaScriptStorage(staged);
        LuaAutoModStorage stagedAutoMod = new LuaAutoModStorage(context, staged, stagedStorage);
        try {
            // Seed the stage with existing per-script settings, AutoMod
            // configuration and statistics so the category uses merge policy.
            for(Script local:scripts)stageLocalScript(staged,prepared,stagedAutoMod,local,true);
            if (zip.has(BACKUP_INDEX)) {
                try {
                    JSONArray manifest = new JSONArray(new String(zip.bytes(BACKUP_INDEX,MAX_INDEX_BYTES),
                            StandardCharsets.UTF_8));
                    if (manifest.length() > MAX_SCRIPTS) throw new IOException("Too many Lua scripts in backup");
                    Set<String> ids = new java.util.HashSet<>();
                    for (int i = 0; i < manifest.length(); i++) {
                        Script safe = fromJson(manifest.getJSONObject(i)).withoutApprovals();
                        if (!ids.add(safe.id)) throw new IOException("Duplicate Lua script in backup");
                        Script local=find(safe.id);
                        if(local!=null) {
                            List<String> networks=new ArrayList<>(local.serverIds);
                            for(String network:safe.serverIds)if(!networks.contains(network))networks.add(network);
                            safe=new Script(safe.id,safe.name,safe.sha256,networks,false,false,false,false,false,"");
                        }
                        String path = "lua_scripts/" + safe.id;
                        byte[] source=zip.bytes(path+".lua",MAX_SOURCE_BYTES);
                        checkedSource(source);
                        if (!hash(source).equals(safe.sha256))
                            throw new IOException("Lua backup integrity check failed");
                        FilePersistence.writeSynced(new File(staged, safe.id + ".lua"), source);
                        boolean autoMod=v4Script(safe);
                        Map<String,String> mergedState=autoModStorage.snapshot(safe.id).copyValues();
                        mergedState.putAll(stagedStorage.inspectBackup(zip,safe.id));
                        stagedAutoMod.restorePortable(safe.id,mergedState,autoMod);
                        if (autoMod) {
                            if (zip.has(path+".config.bin")) {
                                try (InputStream in = new java.io.BufferedInputStream(zip.open(path+".config.bin"))) {
                                    stagedAutoMod.restoreConfigMerged(safe.id, in);
                                }
                            }
                            if (zip.has(path+".stats.bin")) {
                                try (InputStream in = new java.io.BufferedInputStream(zip.open(path+".stats.bin"))) {
                                    stagedAutoMod.restoreStats(safe.id, in);
                                }
                            }
                        }
                        prepared.scripts.add(safe);
                    }
                } catch (JSONException error) {
                    throw new IOException("Invalid Lua backup metadata", error);
                }
            }
            Set<String> imported=new java.util.HashSet<>();for(Script script:prepared.scripts)imported.add(script.id);
            for(Script local:scripts)if(!imported.contains(local.id))
                stageLocalScript(staged,prepared,stagedAutoMod,local,false);
            if(prepared.scripts.size()>MAX_SCRIPTS)throw new IOException("Merged Lua backup exceeds the script limit");
            Set<String> digests=new java.util.HashSet<>();
            for(Script script:prepared.scripts)
                if(!digests.add(script.sha256))throw new IOException("Merged Lua backup contains duplicate script sources");
            writeIndex(new AtomicFile(new File(staged, "index.json")), prepared.scripts);
        } finally {
            stagedAutoMod.close();
        }
    }

    private void stageLocalScript(File staged,PreparedRestore prepared,LuaAutoModStorage stagedAutoMod,
                                  Script local,boolean seedOnly) throws IOException {
        Map<String,String> localState=autoModStorage.snapshot(local.id).copyValues();
        stagedAutoMod.restorePortable(local.id,localState,v4Script(local));
        if(v4Script(local)) {
            java.io.ByteArrayOutputStream config=new java.io.ByteArrayOutputStream();
            autoModStorage.exportConfig(local.id,config);
            stagedAutoMod.restoreConfig(local.id,new java.io.ByteArrayInputStream(config.toByteArray()));
            java.io.ByteArrayOutputStream stats=new java.io.ByteArrayOutputStream();
            autoModStorage.exportStats(local.id,stats);
            stagedAutoMod.restoreStats(local.id,new java.io.ByteArrayInputStream(stats.toByteArray()));
        }
        if(!seedOnly) {
            FilePersistence.writeSynced(new File(staged,local.id+".lua"),sourceBytes(local));
            prepared.scripts.add(local);
        }
    }

    public synchronized void restoreFromBackup(ZipFile zip) throws IOException {
        try (PreparedRestore prepared = prepareRestore(zip)) {
            restorePrepared(prepared);
        }
    }

    private void recoverPreviousDirectory() throws IOException {
        if (!previousDirectory.exists()) return;
        if (!previousDirectory.isDirectory())
            throw new IOException("Invalid Lua recovery directory");
        if (!directory.exists()) {
            // Crash between old-directory move and publish.
            Files.move(previousDirectory.toPath(), directory.toPath(),
                    StandardCopyOption.ATOMIC_MOVE);
        } else {
            // Discard previous copy only with valid published directory/index.
            if (!directory.isDirectory() || !new File(directory, "index.json").isFile())
                throw new IOException("Incomplete Lua replacement");
            FilePersistence.deleteTree(previousDirectory);
        }
    }

    private void installPreparedDirectory(File staged) throws IOException {
        recoverPreviousDirectory();
        autoModStorage.close();
        Files.move(directory.toPath(), previousDirectory.toPath(),
                StandardCopyOption.ATOMIC_MOVE);
        try {
            Files.move(staged.toPath(), directory.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.move(previousDirectory.toPath(), directory.toPath(),
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException recovery) {
                // Retain recovery copy; prevent stale approvals.
                scripts.clear();
                publishPolicies();
                ephemeralLogs.clear();
                ephemeralOutputs.clear();
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
    }

    /** Stage all scripts/state before publish. */
    public synchronized void restorePrepared(PreparedRestore prepared) throws IOException {
        if (!new File(prepared.directory, "index.json").isFile())
            throw new IOException("Prepared Lua restore unavailable");
        installPreparedDirectory(prepared.directory);
        scripts.clear();
        scripts.addAll(prepared.scripts);
        publishPolicies();
        ephemeralLogs.clear();
        ephemeralOutputs.clear();
        FilePersistence.cleanupTree(previousDirectory);
    }

}
