package io.mrarm.irc.lua;

import android.util.AtomicFile;

import io.mrarm.irc.util.BackupArchive;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Portable JSON codec, legacy local-file import and process-local revisions.
 * The SQLite store is the sole writer of current state. */
final class LuaScriptStorage {
    static final int MAX_KEYS = LuaStorageQuota.MAX_KEYS;
    static final int MAX_VALUE_BYTES = LuaStorageQuota.MAX_VALUE_BYTES;
    static final int MAX_TOTAL_BYTES = LuaStorageQuota.MAX_TOTAL_BYTES;
    // JSON can encode one UTF-8 byte as six ASCII bytes (e.g. control
    // characters). Keep the raw storage quota, not an accidental smaller
    // quota for escaped values; allow only the maximum encoded representation.
    static final int MAX_FILE_BYTES = MAX_TOTAL_BYTES * 6 + MAX_KEYS * 6 + 2;
    private static final String PREFIX = "lua_scripts/";
    private final File directory;
    private long nextVersion;
    /** Immutable committed state. Versions are local to this app process. */
    static final class Snapshot {
        final long version;
        private final LinkedHashMap<String, String> values;
        Snapshot(long version, Map<String, String> values) {
            this.version = version;
            this.values = new LinkedHashMap<>(values);
        }
        /** Transport identity is independent of the unique decision revision.
         * Identical content can keep the earlier mirror without authorizing
         * a second commit of an earlier event. */
        Snapshot payload(Snapshot previous) {
            return previous!=null&&values.equals(previous.values)?previous:this;
        }

        /** Small ordered patch, or null when the full revision is cheaper. */
        ArrayList<String> deltaFrom(Snapshot base) {
            if(base==null||version<=base.version)return null;
            java.util.Iterator<String> order=values.keySet().iterator();
            ArrayList<String> delta=new ArrayList<>();
            int full=0,patch=32;
            for(String key:base.values.keySet()){
                if(values.containsKey(key)){
                    if(!key.equals(order.next()))return null;
                }else{
                    delta.add(key);delta.add(null);patch+=32+2*key.length();
                }
            }
            for(Map.Entry<String,String> entry:values.entrySet()){
                String key=entry.getKey(),value=entry.getValue();
                if(!base.values.containsKey(key)&&!key.equals(order.next()))return null;
                int bytes=32+2*(key.length()+value.length());
                full+=bytes;
                if(!value.equals(base.values.get(key))){
                    delta.add(key);delta.add(value);patch+=bytes;
                }
            }
            return !delta.isEmpty()&&delta.size()<=MAX_KEYS*2&&patch<full?delta:null;
        }

        String value(String key){return values.get(key);}
        LinkedHashMap<String,String> copyValues() {
            return new LinkedHashMap<>(values);
        }
        ArrayList<String> pairs() {
            ArrayList<String> pairs = new ArrayList<>();
            for (Map.Entry<String, String> e : values.entrySet()) {
                pairs.add(e.getKey()); pairs.add(e.getValue());
            }
            return pairs;
        }
    }

    LuaScriptStorage(File directory) {
        this.directory = directory;
    }

    static boolean validId(String id) {
        if (id == null) return false;
        try { return UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException ignored) { return false; }
    }

    static boolean validKey(String key) {
        return LuaStorageQuota.validKey(key);
    }

    static boolean validValue(String value) {
        return LuaStorageQuota.encodeValue(value) != null;
    }

    private File file(String scriptId) {
        if (!validId(scriptId)) throw new IllegalArgumentException("Invalid script ID");
        return new File(directory, scriptId + ".state.json");
    }

    static LinkedHashMap<String, String> decode(byte[] data) throws IOException {
        if (data.length > MAX_FILE_BYTES) throw new IOException("Lua state is too large");
        final String json;
        try {
            json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException error) {
            throw new IOException("Invalid Lua storage encoding", error);
        }
        try {
            JSONObject object = new JSONObject(json);
            if (object.length() > MAX_KEYS) throw new IOException("Too many Lua storage keys");
            LinkedHashMap<String, String> entries = new LinkedHashMap<>();
            ArrayList<String> keys = new ArrayList<>();
            java.util.Iterator<String> iterator = object.keys();
            while (iterator.hasNext()) keys.add(iterator.next());
            Collections.sort(keys);
            for (String key : keys) {
                if (!validKey(key) || !(object.opt(key) instanceof String))
                    throw new IOException("Invalid Lua storage entry");
                String value = object.getString(key);
                if (!validValue(value)) throw new IOException("Oversized Lua storage entry");
                entries.put(key, value);
            }
            checkTotal(entries);
            return entries;
        } catch (JSONException error) {
            throw new IOException("Malformed Lua storage", error);
        }
    }

    static void checkTotal(Map<String, String> values) throws IOException {
        LuaStorageQuota.checkTotal(values);
    }

    static byte[] encode(Map<String, String> values) throws IOException {
        checkTotal(values);
        JSONObject object = new JSONObject();
        try {
            for (Map.Entry<String, String> entry : values.entrySet())
                object.put(entry.getKey(), entry.getValue());
        } catch (JSONException error) {
            throw new IOException("Cannot encode Lua storage", error);
        }
        byte[] data = object.toString().getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_FILE_BYTES) throw new IOException("Lua state file too large");
        return data;
    }

    LinkedHashMap<String,String> read(String scriptId) throws IOException {
        File base=file(scriptId);
        try (InputStream in=new AtomicFile(base).openRead()) {
            return decode(LuaScriptStore.readBounded(in,MAX_FILE_BYTES));
        } catch(FileNotFoundException absent) {
            if(base.exists()||new File(base.getPath()+".bak").exists())throw absent;
            return new LinkedHashMap<>();
        }
    }

    synchronized Snapshot newSnapshot(Map<String,String> values) {
        return new Snapshot(++nextVersion,values);
    }

    synchronized void exportValues(BackupArchive.Writer zip,String id,Map<String,String> values) throws IOException {
        if(!values.isEmpty())zip.put(PREFIX+id+".state.json",encode(values));
    }

    synchronized void delete(String scriptId) {
        if (validId(scriptId)) {
            new AtomicFile(file(scriptId)).delete();
        }
    }

    /** Retry cleanup after a committed migration only if an AtomicFile remains. */
    synchronized boolean deleteIfPresent(String scriptId) {
        File base=file(scriptId),bak=new File(base.getPath()+".bak"),next=new File(base.getPath()+".new");
        if(base.exists()||bak.exists()||next.exists())delete(scriptId);
        return !base.exists()&&!bak.exists()&&!next.exists();
    }

    /** Decode and validate the portable state before installing a staged database. */
    Map<String,String> inspectBackup(BackupArchive zip,String id) throws IOException {
        String name=PREFIX+id+".state.json";
        return zip.has(name)?decode(zip.bytes(name,MAX_FILE_BYTES)):Collections.emptyMap();
    }
}
