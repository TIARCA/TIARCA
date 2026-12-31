package io.mrarm.irc.lua;
import java.util.LinkedHashMap;
import java.util.List;
import java.io.RandomAccessFile;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.core.content.FileProvider;
import org.json.JSONException;
import org.json.JSONArray;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** Parent-only validated JSONL appends with storage consent; no moderation parsing. */
final class LuaScriptJournal {
    static final class PurgeResult { final long bytes;final int files;PurgeResult(long bytes,int files){this.bytes=bytes;this.files=files;} }
    private final Context context;
    // Bounded counters; read actual size.
    private final LinkedHashMap<String,long[]> results = new LinkedHashMap<String,long[]>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String,long[]> eldest) { return size() > 128; }
    };
    LuaScriptJournal(Context context) { this.context = context.getApplicationContext(); }

    private File file(String script, String server) {
        if (!LuaScriptStorage.validId(script) || !LuaScriptStorage.validId(server))
            throw new IllegalArgumentException("Invalid journal scope");
        return new File(new File(new File(context.getFilesDir(), "lua_journals"), script),
                server + ".jsonl");
    }

    private static byte[] lineBytes(String line) throws IOException {
        if (line == null || line.length() == 0 || line.length()>8192 ||
                line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0)
            throw new IOException("Invalid journal line");
        byte[] record=(line+"\n").getBytes(StandardCharsets.UTF_8);
        if(record.length>8193)throw new IOException("Invalid journal line");
        try {
            new JSONObject(line); // Enforce a single JSON object per line.
        } catch (JSONException error) {
            throw new IOException("Journal line must be a JSON object", error);
        }
        return record;
    }

    synchronized String plan(String script,String server,List<String> lines) throws IOException {
        if(lines.isEmpty())return "";
        return planAt(size(script,server),lines);
    }
    static String planAt(long offset,List<String> lines) throws IOException {
        JSONArray p=new JSONArray().put(offset);
        for(String line:lines){lineBytes(line);p.put(line);}
        return p.toString();
    }

    static long planEnd(String plan) throws IOException {
        try{
            JSONArray p=new JSONArray(plan);long end=p.getLong(0);
            for(int i=1;i<p.length();i++)end+=lineBytes(p.getString(i)).length;
            return end;
        }catch(JSONException failure){throw new IOException("Invalid journal plan",failure);}
    }
    synchronized int applyPlan(String script,String server,String plan) throws IOException {
        return plan.isEmpty()?0:applyPlans(script,server,java.util.Collections.singletonList(plan));
    }
    synchronized int applyPlans(String script,String server,List<String> plans) throws IOException {
        if(plans.isEmpty())return 0;
        int count=0;
        try{
            File f=file(script,server);
            if(!f.getParentFile().isDirectory()&&!f.getParentFile().mkdirs())
                throw new IOException("Cannot create journal directory");
            try(RandomAccessFile out=new RandomAccessFile(f,"rw")){
                long length=out.length();
                byte[] prefix=null;
                for(String plan:plans){
                    JSONArray p=new JSONArray(plan);
                    long offset=p.getLong(0);
                    if(offset<0||length<offset)throw new IOException("Journal prefix missing");
                    out.seek(offset);
                    for(int i=1;i<p.length();i++){
                        byte[] data=lineBytes(p.getString(i));
                        int matched=(int)Math.min(data.length,length-offset);
                        if(matched>0){
                            if(prefix==null)prefix=new byte[8193];
                            out.readFully(prefix,0,matched);
                            for(int k=0;k<matched;k++)if(prefix[k]!=data[k])
                                throw new IOException("Journal plan conflict");
                        }
                        if(matched<data.length)out.write(data,matched,data.length-matched);
                        offset+=data.length;length=Math.max(length,offset);
                        count++;
                    }
                }
                out.getFD().sync();
            }
            return count;
        }catch(JSONException failure){throw new IOException("Invalid journal plan",failure);}
    }

    synchronized void recordResult(String script, String server, boolean success) {
        long[] counts = results.computeIfAbsent(script + ":" + server, k -> new long[2]);
        counts[success ? 0 : 1]++;
    }

    synchronized String status(String script, String server) {
        long[] counts = results.get(script + ":" + server);
        return size(script, server) + " " + (counts == null ? 0 : counts[0]) + " " + (counts == null ? 0 : counts[1]);
    }

    synchronized long size(String script, String server) {
        return file(script, server).length();
    }

    /** Delete only active and archived journal files for the requested script scope. */
    synchronized PurgeResult purge(String script,String server,boolean allNetworks) throws IOException {
        if(!LuaScriptStorage.validId(script)||(!allNetworks&&!LuaScriptStorage.validId(server)))
            throw new IOException("Invalid journal purge scope");
        File root=new File(new File(context.getFilesDir(),"lua_journals"),script);
        if(!root.exists())return new PurgeResult(0,0);
        if(!root.isDirectory())throw new IOException("Journal path is not a directory");
        long bytes=0;int count=0;File[] active=root.listFiles();
        if(active==null)throw new IOException("Cannot enumerate journal files");
        for(File entry:active) {
            if(entry.isFile()&&entry.getName().endsWith(".jsonl")
                    &&(allNetworks||entry.getName().equals(server+".jsonl"))) {
                bytes+=entry.length();Files.delete(entry.toPath());count++;
            } else if(allNetworks&&"archives".equals(entry.getName())&&entry.isDirectory()) {
                File[] archives=entry.listFiles();if(archives==null)throw new IOException("Cannot enumerate journal archives");
                for(File archive:archives)if(archive.isFile()&&archive.getName().endsWith(".jsonl")) {
                    bytes+=archive.length();Files.delete(archive.toPath());count++;
                }
            } else if(!allNetworks&&"archives".equals(entry.getName())&&entry.isDirectory()) {
                File[] archives=entry.listFiles();if(archives==null)throw new IOException("Cannot enumerate journal archives");
                for(File archive:archives)if(archive.isFile()&&archive.getName().startsWith(server+"-")
                        &&archive.getName().endsWith(".jsonl")) {bytes+=archive.length();Files.delete(archive.toPath());count++;}
            }
        }
        if(allNetworks)results.keySet().removeIf(key->key.startsWith(script+":"));
        else results.remove(script+":"+server);
        return new PurgeResult(bytes,count);
    }

    synchronized long purgeBytes(String script,String server,boolean allNetworks) throws IOException {
        if(!LuaScriptStorage.validId(script)||(!allNetworks&&!LuaScriptStorage.validId(server)))
            throw new IOException("Invalid journal purge scope");
        File root=new File(new File(context.getFilesDir(),"lua_journals"),script);
        if(!root.isDirectory())return 0;
        long bytes=0;File[] entries=root.listFiles();if(entries==null)throw new IOException("Cannot enumerate journal files");
        for(File entry:entries) {
            if(entry.isFile()&&entry.getName().endsWith(".jsonl")
                    &&(allNetworks||entry.getName().equals(server+".jsonl")))bytes+=entry.length();
            else if(entry.isDirectory()&&"archives".equals(entry.getName())) {
                File[] archives=entry.listFiles();if(archives==null)throw new IOException("Cannot enumerate journal archives");
                for(File archive:archives)if(archive.isFile()&&archive.getName().endsWith(".jsonl")
                        &&(allNetworks||archive.getName().startsWith(server+"-")))bytes+=archive.length();
            }
        }
        return bytes;
    }

    private static String safeLabel(String value, String fallback) {
        String label = value == null ? "" : value.toLowerCase(Locale.ROOT)
                .replaceFirst("\\.lua$", "").replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("^-+|-+$", "");
        return label.isEmpty() ? fallback : label.substring(0, Math.min(40, label.length()));
    }

    private File exportFile(String script, String server, String scriptName,
                            String networkName, long now, String suffix) throws IOException {
        File cache = new File(context.getCacheDir(), "diagnostics");
        if (!cache.isDirectory() && !cache.mkdirs())
            throw new IOException("Cannot create export cache");
        String prefix = safeLabel(scriptName, "tiarca-journal-" + script.substring(0, 8))
                + "-" + safeLabel(networkName, server.substring(0, 8)) + "-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(now * 1000L))
                + "-" + suffix;
        // Unique export even within a second.
        for (int i = 0; i < 1000; i++) {
            File output = new File(cache, prefix + (i == 0 ? "" : "-" + i) + ".jsonl");
            if (output.createNewFile()) return output;
        }
        throw new IOException("Too many exports in the same second");
    }

    synchronized File snapshot(String script, String server, String scriptName,
                               String networkName, int hours, long now) throws IOException {
        File source = file(script, server);
        if (!source.isFile() || source.length() == 0)
            throw new IOException("No journal records");
        if (hours < 0 || hours > 8760 || now <= 0 || now > Long.MAX_VALUE / 1000L)
            throw new IOException("Invalid export interval");
        File output = exportFile(script, server, scriptName, networkName, now,
                hours == 0 ? "full" : hours + "h");
        boolean ok = false;
        try {
            if (hours == 0) Files.copy(source.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            else copyRange(source, output, now - hours * 3600L, now);
            ok = true;
            return output;
        } finally {
            if (!ok) output.delete();
        }
    }

    // Export interval only; carry omitted dictionary metadata, not messages. First export line may exceed append limit; source unchanged.
    static void copyRange(File source, File output, long from, long to) throws IOException {
        long epoch = Long.MIN_VALUE, segment = Long.MIN_VALUE;
        boolean any = false;
        JSONArray pending = new JSONArray();
        int pendingBytes = 0;
        try (BufferedReader in = Files.newBufferedReader(source.toPath(), StandardCharsets.UTF_8);
             BufferedWriter out = Files.newBufferedWriter(output.toPath(), StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                JSONObject record = new JSONObject(line);
                long ts = record.getLong("ts");
                long ep = record.optLong("epoch", 0), seg = record.optLong("segment", 0);
                if (ep != epoch || seg != segment) {
                    epoch = ep; segment = seg;
                    pending = new JSONArray(); pendingBytes = 0;
                }
                JSONArray defs = record.optJSONArray("defs");
                if (defs != null) {
                    pendingBytes += defs.toString().getBytes(StandardCharsets.UTF_8).length;
                    for (int i = 0; i < defs.length(); i++) pending.put(defs.get(i));
                    if (pending.length() > 4096 || pendingBytes > 524288)
                        throw new IOException("Journal dictionary exceeds export limit");
                }
                if (ts < from || ts > to) continue;
                if (pending.length() > 0) record.put("defs", pending);
                out.write(record.toString());
                out.newLine();
                any = true;
                pending = new JSONArray(); pendingBytes = 0;
            }
        } catch (JSONException error) {
            throw new IOException("Invalid timestamped JSONL journal", error);
        }
        if (!any) throw new IOException("No journal records in requested interval");
    }

    /** Rename to durable private archive before sharing; cancelled chooser cannot erase it. */
    synchronized File rotate(String script, String server, String scriptName, String networkName) throws IOException {
        return copyForSharing(rotateArchive(script, server), script, server, scriptName, networkName);
    }

    /** Rotate before next append without cache copy. */
    synchronized File rotateArchive(String script, String server) throws IOException {
        File current = file(script, server);
        if (!current.isFile() || current.length() == 0)
            throw new IOException("No journal records to rotate");
        File directory = new File(current.getParentFile(), "archives");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Cannot create journal archive directory");
        File archive = new File(directory, server + "-" +
                System.currentTimeMillis() + "-" + UUID.randomUUID() + ".jsonl");
        // Atomic rename before share; copy failure preserves archive.
        Files.move(current.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE);
        return archive;
    }

    /** Recover latest archive after interrupted share. */
    synchronized File snapshotLastArchive(String script, String server, String scriptName, String networkName) throws IOException {
        return copyForSharing(latestArchive(script, server), script, server, scriptName, networkName);
    }

    synchronized File latestArchive(String script, String server) throws IOException {
        File directory = new File(file(script, server).getParentFile(), "archives");
        File[] candidates = directory.listFiles((dir, name) ->
                name.startsWith(server + "-") && name.endsWith(".jsonl"));
        if (candidates == null || candidates.length == 0)
            throw new IOException("No previous journal archive");
        java.util.Arrays.sort(candidates, java.util.Comparator.comparing(File::getName));
        return requireArchive(script, server, candidates[candidates.length - 1].getName());
    }

    /** Resolve exact archive within script/network. */
    File requireArchive(String script, String server, String name) throws IOException {
        File directory = new File(file(script, server).getParentFile(), "archives");
        if (name == null || !name.matches(java.util.regex.Pattern.quote(server)
                + "-[0-9]+-[0-9a-fA-F-]{36}\\.jsonl"))
            throw new IOException("Invalid archive name");
        File archive = new File(directory, name);
        if (!archive.getCanonicalFile().equals(archive.getAbsoluteFile()) ||
                !archive.isFile() || archive.length() == 0)
            throw new IOException("Archive unavailable");
        return archive;
    }

    static String archiveExportName(String scriptName, String networkName, File archive) {
        return safeLabel(scriptName, "tiarca-journal") + "-" +
                safeLabel(networkName, "network") + "-" +
                new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(archive.lastModified()))
                + "-archive.jsonl";
    }

    /** Verify saved destination, not chooser; immutable archive only. */
    static String copyVerified(File archive, java.io.OutputStream destination,
                               java.util.concurrent.Callable<java.io.InputStream> reopen) throws IOException {
        if (destination == null) throw new IOException("Cannot open destination");
        String expected;
        try (java.io.OutputStream out = destination;
             java.io.InputStream in = new java.io.FileInputStream(archive)) {
            expected = digest(in, out);
            out.flush();
        }
        try (java.io.InputStream saved = reopen.call()) {
            if (saved == null || !expected.equals(digest(saved, null)))
                throw new IOException("Saved file does not match archive");
        } catch (IOException error) { throw error; }
        catch (Exception error) { throw new IOException("Cannot verify saved file", error); }
        return expected;
    }

    private static String digest(java.io.InputStream in, java.io.OutputStream out) throws IOException {
        final java.security.MessageDigest md;
        try { md = java.security.MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) != -1) {
            md.update(buffer, 0, n);
            if (out != null) out.write(buffer, 0, n);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : md.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    /** Confirmed deletion rechecks exact source digest. */
    void deleteConfirmedArchive(String script, String server, String name, String verifiedDigest)
            throws IOException {
        File archive = requireArchive(script, server, name);
        if (verifiedDigest == null || !verifiedDigest.matches("[0-9a-f]{64}"))
            throw new IOException("Export not verified");
        try (java.io.InputStream in = new java.io.FileInputStream(archive)) {
            if (!verifiedDigest.equals(digest(in, null)))
                throw new IOException("Archive changed since export");
        }
        Files.delete(archive.toPath());
    }

    private File copyForSharing(File source, String script, String server,
                                String scriptName, String networkName) throws IOException {
        File output = exportFile(script, server, scriptName, networkName,
                System.currentTimeMillis() / 1000L, "archive");
        boolean ok = false;
        try {
            Files.copy(source.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            ok = true;
            return output;
        } finally {
            if (!ok) output.delete();
        }
    }

    void share(File snapshot) {
        Uri uri = FileProvider.getUriForFile(context,
                context.getPackageName() + ".fileprovider", snapshot);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/x-ndjson");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(send, "Export Lua journal");
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(chooser);
    }
}
