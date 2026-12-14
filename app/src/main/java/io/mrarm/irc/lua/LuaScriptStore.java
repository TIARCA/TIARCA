package io.mrarm.irc.lua;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.AtomicFile;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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
import java.util.UUID;

import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;

/**
 * Main-process ownership of user-imported Lua scripts. Actual execution always
 * happens elsewhere in the Android isolated service. Metadata and sources are
 * app-private and bounded; no downloaded plugins or executable binaries.
 */
public final class LuaScriptStore {
    public static final int MAX_SCRIPTS = 8;
    public static final int MAX_SOURCE_BYTES = 128 * 1024;
    public static final int MAX_NETWORKS_PER_SCRIPT = 16;

    // Each entry can contain 16 UUIDs plus an escaped UTF-16 name/error.
    // 4 KiB per script covers the worst legal JSON representation.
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
        // The sole per-script network allowlist. Old JSON is normalized on read.
        public final List<String> serverIds;
        public final boolean enabled;
        public final boolean allowSend;
        public final boolean allowUserInfo;
        public final boolean allowModeration;
        public final boolean allowStorage;
        public final String error;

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

        boolean isEnabledOn(String networkId) {
            return enabled && networkId != null && serverIds.contains(networkId);
        }

        Script withoutApprovals() {
            return configured(Collections.emptyList(),false,false,false,false,false,"");
        }

        Script configured(List<String> networks, boolean enabled, boolean allowSend,
                          boolean allowUserInfo, boolean allowModeration,
                          boolean allowStorage, String error) {
            return new Script(id, name, sha256, networks, enabled, enabled && allowSend,
                    enabled && allowUserInfo, enabled && allowModeration,
                    enabled && allowStorage, error);
        }
    }

    private final Context context;
    private final File directory;
    private final File approvalMarker;
    // Local recovery data must never be copied by Android Auto Backup:
    // the previous index can contain same-device execution approvals.
    private final File previousDirectory;
    private final AtomicFile index;
    private final LuaScriptStorage storage;
    private final LuaAutoModStorage autoModStorage;
    private final ArrayList<Script> scripts = new ArrayList<>();
    private final Map<String, String> ephemeralLogs = new HashMap<>();
    private final Map<String, Output> ephemeralOutputs = new HashMap<>();

    /** Local UI output; it is never an IRC message and is not restored from backup. */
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
            // Android Auto Backup restores the script sources and index, but not
            // files in getNoBackupFilesDir(). Never inherit script permissions.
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
    }

    private void load() {
        try {
            // openRead also recovers a legacy AtomicFile .bak when the base is absent.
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
            // A malformed metadata file is never an excuse to enable a script.
            scripts.clear();
        }
    }

    // Script filenames also appear in local server-tab notices: never accept
    // separators, control characters or Unicode line separators from SAF/ZIP.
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
        if (!validId(id) || !hash.matches("[a-f0-9]{64}"))
            throw new JSONException("Invalid Lua metadata");
        String name = obj.optString("name", "script.lua");
        if (!validScriptName(name))
            throw new JSONException("Invalid Lua filename");
        // Metadata written by older versions has only "server". Read it
        // without losing existing approvals during a same-device APK upgrade.
        ArrayList<String> servers = new ArrayList<>();
        JSONArray selected = obj.optJSONArray("servers");
        if (obj.has("servers") && selected == null)
            throw new JSONException("Malformed Lua network list");
        if (selected != null) {
            if (selected.length() > MAX_NETWORKS_PER_SCRIPT)
                throw new JSONException("Too many Lua network approvals");
            for (int i = 0; i < selected.length(); i++) {
                String network = selected.getString(i);
                if (!validId(network) || servers.contains(network))
                    throw new JSONException("Invalid or repeated Lua network UUID");
                servers.add(network);
            }
        } else {
            String legacy = obj.optString("server", "");
            if (!legacy.isEmpty()) {
                if (!validId(legacy)) throw new JSONException("Invalid Lua server UUID");
                servers.add(legacy);
            }
        }
        if (obj.optBoolean("enabled", false) && servers.isEmpty())
            throw new JSONException("Enabled Lua script has no approved network");
        return new Script(id, name, hash, servers, obj.optBoolean("enabled", false),
                obj.optBoolean("send", false), obj.optBoolean("users", false),
                obj.optBoolean("moderation", false), obj.optBoolean("storage", false),
                boundedError(obj.optString("error", "")));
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
    }

    private static void writeIndex(AtomicFile target, List<Script> entries) throws IOException {
        JSONArray array = new JSONArray();
        try {
            for (Script s : entries) array.put(toJson(s));
        } catch (JSONException error) {
            throw new IOException("Cannot encode Lua metadata", error);
        }
        byte[] bytes = encodeIndex(array);
        FileOutputStream stream = target.startWrite();
        try {
            stream.write(bytes);
            stream.getFD().sync();
            target.finishWrite(stream);
        } catch (IOException | RuntimeException error) {
            target.failWrite(stream);
            throw error;
        }
        // AtomicFile can report a failed rename only through logging.
        try (InputStream input = target.openRead()) {
            if (!java.util.Arrays.equals(bytes, readBounded(input, MAX_INDEX_BYTES)))
                throw new IOException("Lua index write verification failed");
        }
    }

    private static boolean validId(String id) {
        if (id == null) return false;
        try {
            return UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    private File sourceFile(String id) {
        if (!validId(id)) throw new IllegalArgumentException("Invalid Lua script ID");
        return new File(directory, id + ".lua");
    }

    static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (input == null) throw new IOException("No script input");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (out.size() + count > maxBytes)
                throw new IOException("Lua script is too large");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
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

    // Updated sources are staged under their digest. The atomic index is the
    // commit point: a process death before it changes leaves the old source valid.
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

    private void writeSource(String id, byte[] data) throws IOException {
        writeSourceFile(sourceFile(id), data);
    }

    private static void writeSourceFile(File file, byte[] data) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(data);
            output.getFD().sync();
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
        if (!validId(id) || find(id) != null) throw new IOException("Duplicate/invalid script ID");
        Script script = new Script(id, displayName, digest, Collections.emptyList(),
                false, false, false, false, false, "");
        writeSource(id, data);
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
        // Read potentially remote SAF streams outside the store monitor.
        SourceDocument document = readDocument(uri);
        synchronized (this) {
            return importData(document.name, document.bytes, null);
        }
    }

    /** Explicit, confirmed replacement: never remove or recreate the storage UUID. */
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
        writeSourceFile(staged, document.bytes);
        // If metadata save fails, replace() restores the old in-memory entry.
        // The previous source and all persistent state remain untouched.
        replace(before, after);
        ephemeralLogs.remove(before.id);
        ephemeralOutputs.remove(before.id);
        // A coordinator load may still hold the previous Script snapshot.
        // Keep old sources until the next app process starts, rather than
        // letting an in-flight read disable the newly updated script.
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
            if (!validId(network) || !configured.contains(network))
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
            // An in-memory failure still disables execution in this process.
            int i = scripts.indexOf(s);
            if (i >= 0) scripts.set(i, s.configured(s.serverIds, false, false,
                    false, false, false, reason));
        }
        // Only alert for an automatic transition from enabled to disabled.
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

    /** Committed state is cached in the main process, shared across network VMs. */
    synchronized ArrayList<String> storageSnapshot(String id) throws IOException {
        return LuaModerationPolicy.v4Script(find(id))
                ? storage.newSnapshot(autoModStorage.portable(id)).pairs()
                : storage.snapshot(id).pairs();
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
        return LuaModerationPolicy.v4Script(script)
                ? autoModStorage.snapshot(id,server,archiveWire,eventSeconds,timer,channel,command,account)
                : storage.snapshot(id);
    }

    synchronized LuaScriptStorage.Snapshot prepareAutoModSamples(String id,String server,long revision,
                                                                 String channel,String description) throws IOException {
        Script script=requireStorage(id,server);
        if(!LuaModerationPolicy.v4Script(script)||!script.allowUserInfo)
            throw new IOException("AutoMod sample permission revoked");
        return autoModStorage.prepareSamples(id,revision,channel,description);
    }

    synchronized boolean commitStorage(String id,String server,long revision,List<String> actions,String source)
            throws IOException {
        Script script=requireStorage(id,server);
        if(source!=null&&!LuaModerationPolicy.v4Script(script))
            throw new IOException("Invalid AutoMod inbox receipt");
        return LuaModerationPolicy.v4Script(script)
                ? autoModStorage.commit(id,revision,actions,source)
                : storage.applyBatch(id,revision,actions).version != revision;
    }
    synchronized void compactAutoModFreedPages() {
        autoModStorage.compactFreedPages();
    }

    long autoModDiskBytes() {
        return io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy.diskBytes(
                new File(autoModStorage.getDatabaseName()));
    }

    synchronized boolean autoModInboxAcked(String script,String source) {
        return autoModStorage.inboxAcked(script,source);
    }
    synchronized void forgetAutoModInboxAck(String script,String source) {
        autoModStorage.forgetInboxAck(script,source);
    }
    synchronized void purgeOldAutoModInboxAcks(String session) {
        autoModStorage.purgeOldInboxAcks(session);
    }

    synchronized void applyStorage(String id, String server, String operation,
                                   String key, String value) throws IOException {
        Script script = find(id);
        if (script == null || !script.isEnabledOn(server) ||
                !script.allowStorage) return;
        if(LuaModerationPolicy.v4Script(script)) {
            long revision=autoModStorage.snapshot(id,server,null,System.currentTimeMillis()/1000,false).version;
            autoModStorage.commit(id,revision,java.util.Arrays.asList(operation,key,value));
        } else storage.apply(id, operation, key, value);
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
            // Do not show a script as removed when an I/O failure leaves its
            // previous (possibly enabled) approval intact on disk.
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
            // An interrupted reset must not disagree with the persisted index
            // and silently re-enable old script permissions on next launch.
            scripts.addAll(previous);
            throw error;
        }
        ephemeralLogs.clear();
        ephemeralOutputs.clear();
        for (Script script : previous) storage.delete(script.id);
        storage.invalidateAll();
        autoModStorage.clearAll();
        File[] files = directory.listFiles();
        if (files != null)
            for (File f : files)
                if (f.isFile() && (f.getName().endsWith(".lua") ||
                        f.getName().endsWith(".state.json"))) f.delete();
    }

    public synchronized void exportToBackup(ZipFile zip, ZipParameters params)
            throws IOException {
        JSONArray manifest = new JSONArray();
        try {
            for (Script s : scripts) {
                // Never export approvals: backup restoration always requires new consent.
                JSONObject data = toJson(s.withoutApprovals());
                manifest.put(data);
                params.setFileNameInZip("lua_scripts/" + s.id + ".lua");
                zip.addStream(new ByteArrayInputStream(sourceBytes(s)), params);
                if(LuaModerationPolicy.v4Script(s)) {
                    storage.exportValues(zip,params,s.id,autoModStorage.portable(s.id));
                    File config=File.createTempFile("automod-config-", ".bin", context.getCacheDir());
                    try {
                        try(java.io.OutputStream out=new java.io.BufferedOutputStream(new java.io.FileOutputStream(config))) {
                            autoModStorage.exportConfig(s.id,out);
                        }
                        params.setFileNameInZip("lua_scripts/"+s.id+".config.bin");
                        try(InputStream in=new java.io.BufferedInputStream(new java.io.FileInputStream(config))) {
                            zip.addStream(in,params);
                        }
                    } finally {config.delete();}
                    File stats=File.createTempFile("automod-stats-", ".bin", context.getCacheDir());
                    try {
                        try(java.io.OutputStream out=new java.io.BufferedOutputStream(new java.io.FileOutputStream(stats))) {
                            autoModStorage.exportStats(s.id,out);
                        }
                        params.setFileNameInZip("lua_scripts/"+s.id+".stats.bin");
                        try(InputStream in=new java.io.BufferedInputStream(new java.io.FileInputStream(stats))) {
                            zip.addStream(in,params);
                        }
                    } finally {stats.delete();}
                } else storage.export(zip, params, s.id);
            }
            params.setFileNameInZip(BACKUP_INDEX);
            zip.addStream(new ByteArrayInputStream(
                    encodeIndex(manifest)), params);
        } catch (JSONException error) {
            throw new IOException(error);
        }
    }

    /** Validated metadata and bounded source/state snapshots, without permissions. */
    public static final class PreparedRestore {
        private final List<Script> scripts = new ArrayList<>();
        private final Map<String, byte[]> sources = new HashMap<>();
        private final Map<String, byte[]> stored = new HashMap<>();
        private PreparedRestore() { }
    }

    public synchronized PreparedRestore prepareRestore(ZipFile zip) throws IOException {
        PreparedRestore prepared = new PreparedRestore();
        FileHeader header = zip.getFileHeader(BACKUP_INDEX);
        if (header == null) return prepared;
        List<Script> restored = prepared.scripts;
        Map<String, byte[]> data = prepared.sources;
        Map<String, byte[]> stored = prepared.stored;
        try (InputStream input = zip.getInputStream(header)) {
            JSONArray manifest = new JSONArray(new String(readBounded(input, MAX_INDEX_BYTES),
                    StandardCharsets.UTF_8));
            if (manifest.length() > MAX_SCRIPTS) throw new IOException("Too many Lua scripts in backup");
            for (int i = 0; i < manifest.length(); i++) {
                Script entry = fromJson(manifest.getJSONObject(i));
                if (data.containsKey(entry.id)) throw new IOException("Duplicate Lua script in backup");
                FileHeader sourceHeader = zip.getFileHeader("lua_scripts/" + entry.id + ".lua");
                if (sourceHeader == null) throw new IOException("Lua source missing from backup");
                byte[] source;
                try (InputStream in = zip.getInputStream(sourceHeader)) {
                    source = readBounded(in, MAX_SOURCE_BYTES);
                }
                checkedSource(source);
                if (!hash(source).equals(entry.sha256))
                    throw new IOException("Lua backup integrity check failed");
                data.put(entry.id, source);
                stored.put(entry.id, storage.inspectBackup(zip, entry.id));
                if(LuaModerationPolicy.v4Script(entry)) {
                    byte[] previous=stored.get(entry.id);
                    if(previous!=null) {
                        Map<String,String> values=LuaScriptStorage.decode(previous);
                        LuaAutoModConfig.migrate(null,values.get("v4.cfg"),values.get("v4.allow"));
                    }
                    FileHeader config=zip.getFileHeader("lua_scripts/"+entry.id+".config.bin");
                    if(config!=null)try(InputStream in=new java.io.BufferedInputStream(zip.getInputStream(config))) {
                        LuaAutoModConfigStorage.read(null,entry.id,in);
                    }
                    FileHeader stats=zip.getFileHeader("lua_scripts/"+entry.id+".stats.bin");
                    if(stats!=null)try(InputStream in=new java.io.BufferedInputStream(zip.getInputStream(stats))) {
                        LuaAutoModStatsStorage.read(null,entry.id,in);
                    }
                }
                restored.add(entry.withoutApprovals());
            }
        } catch (JSONException error) {
            throw new IOException("Invalid Lua backup metadata", error);
        }
        return prepared;
    }

    public synchronized void restoreFromBackup(ZipFile zip) throws IOException {
        restorePrepared(zip, prepareRestore(zip));
    }

    private static void deleteTree(File path) throws IOException {
        if (Files.isDirectory(path.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            File[] children = path.listFiles();
            if (children == null) throw new IOException("Cannot list Lua recovery directory");
            for (File child : children) deleteTree(child);
        }
        Files.deleteIfExists(path.toPath());
    }

    private void recoverPreviousDirectory() throws IOException {
        if (!previousDirectory.exists()) return;
        if (!previousDirectory.isDirectory())
            throw new IOException("Invalid Lua recovery directory");
        if (!directory.exists()) {
            // The process died after moving the old directory but before
            // publishing the fully prepared replacement.
            Files.move(previousDirectory.toPath(), directory.toPath(),
                    StandardCopyOption.ATOMIC_MOVE);
        } else {
            // Both directories exist only after the complete replacement was
            // published. Never discard the previous copy if the new index
            // is missing or the active path is not a directory.
            if (!directory.isDirectory() || !new File(directory, "index.json").isFile())
                throw new IOException("Incomplete Lua replacement");
            deleteTree(previousDirectory);
        }
    }

    private void installPreparedDirectory(File staged) throws IOException {
        recoverPreviousDirectory();
        autoModStorage.close();
        storage.invalidateAll();
        Files.move(directory.toPath(), previousDirectory.toPath(),
                StandardCopyOption.ATOMIC_MOVE);
        try {
            Files.move(staged.toPath(), directory.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.move(previousDirectory.toPath(), directory.toPath(),
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException recovery) {
                // Keep the previous copy for next startup and prevent stale
                // approvals from running against an unavailable active store.
                scripts.clear();
                ephemeralLogs.clear();
                ephemeralOutputs.clear();
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
    }

    /** Stage all sources, state and AutoMod SQL data before changing the
     * active directory. All imported metadata is stripped of approvals. */
    public synchronized void restorePrepared(ZipFile zip, PreparedRestore prepared)
            throws IOException {
        File staged = Files.createTempDirectory(context.getNoBackupFilesDir().toPath(),
                "lua-restore-stage-").toFile();
        try {
            LuaScriptStorage stagedStorage = new LuaScriptStorage(staged);
            LuaAutoModStorage stagedAutoMod = new LuaAutoModStorage(context, staged, stagedStorage);
            List<Script> replacement = new ArrayList<>();
            try {
                for (Script item : prepared.scripts) {
                    Script safe = item.withoutApprovals();
                    writeSourceFile(new File(staged, safe.id + ".lua"), prepared.sources.get(safe.id));
                    stagedStorage.restoreValidated(safe.id, prepared.stored.get(safe.id));
                    if (LuaModerationPolicy.v4Script(safe)) {
                        FileHeader config = zip.getFileHeader("lua_scripts/" + safe.id + ".config.bin");
                        if (config != null) {
                            try (InputStream in = new java.io.BufferedInputStream(zip.getInputStream(config))) {
                                stagedAutoMod.restoreConfig(safe.id, in);
                            }
                        }
                        FileHeader stats = zip.getFileHeader("lua_scripts/" + safe.id + ".stats.bin");
                        if (stats != null) {
                            try (InputStream in = new java.io.BufferedInputStream(zip.getInputStream(stats))) {
                                stagedAutoMod.restoreStats(safe.id, in);
                            }
                        }
                    }
                    replacement.add(safe);
                }
                writeIndex(new AtomicFile(new File(staged, "index.json")), replacement);
            } finally {
                stagedAutoMod.close();
            }
            installPreparedDirectory(staged);
            scripts.clear();
            scripts.addAll(replacement);
            ephemeralLogs.clear();
            ephemeralOutputs.clear();
            // The replacement is committed. A cleanup error must not report
            // that the previous scripts are still active.
            try {
                deleteTree(previousDirectory);
            } catch (IOException failure) {
                android.util.Log.w("TIARCA-Lua", "Previous Lua restore cleanup deferred", failure);
            }
        } finally {
            try {
                deleteTree(staged);
            } catch (IOException failure) {
                android.util.Log.w("TIARCA-Lua", "Staged Lua restore cleanup deferred", failure);
            }
        }
    }

}
