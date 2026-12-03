package io.mrarm.irc.lua;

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
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Generic script-owned append-only JSONL storage. Only the parent process
 * accesses the filesystem; isolated Lua can request one validated line at a
 * time with its persistent-data consent. Never parses moderation decisions.
 */
final class LuaScriptJournal {
    private final Context context;
    // Bounded per-script/network counters; size is read from the actual file.
    private final java.util.LinkedHashMap<String,long[]> results = new java.util.LinkedHashMap<String,long[]>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String,long[]> eldest) { return size() > 128; }
    };
    LuaScriptJournal(Context context) { this.context = context.getApplicationContext(); }

    private File file(String script, String server) {
        if (!LuaScriptStorage.validId(script) || !LuaScriptStorage.validId(server))
            throw new IllegalArgumentException("Invalid journal scope");
        return new File(new File(new File(context.getFilesDir(), "lua_journals"), script),
                server + ".jsonl");
    }

    synchronized void append(String script, String server, String line) throws IOException {
        if (line == null || line.length() == 0 || line.indexOf('\n') >= 0 ||
                line.indexOf('\r') >= 0 ||
                line.getBytes(StandardCharsets.UTF_8).length > 8192)
            throw new IOException("Invalid journal line");
        try {
            new JSONObject(line); // Enforce a single JSON object per line.
        } catch (JSONException error) {
            throw new IOException("Journal line must be a JSON object", error);
        }
        File f = file(script, server);
        if (!f.getParentFile().isDirectory() && !f.getParentFile().mkdirs())
            throw new IOException("Cannot create journal directory");
        try (FileOutputStream out = new FileOutputStream(f, true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.write('\n');
        }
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
        // Never overwrite an earlier share, even when two exports occur in the same second.
        for (int i = 0; i < 1000; i++) {
            File output = new File(cache, prefix + (i == 0 ? "" : "-" + i) + ".jsonl");
            if (output.createNewFile()) return output;
        }
        throw new IOException("Too many exports in the same second");
    }

    synchronized File snapshot(String script, String server) throws IOException {
        return snapshot(script, server, null, null, 0, System.currentTimeMillis() / 1000L);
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

    // Only events in the interval are exported. Carry forward dictionary
    // definitions from omitted records in the same Harvester epoch/segment.
    // These are metadata, not old messages. The export can have a larger
    // first line than the append limit; the original journal is untouched.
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

    /**
     * Start a fresh journal without destroying the old one.  The previous file
     * is renamed into a durable private archive before it is shared; cancelling
     * the Android chooser cannot delete the previous events.
     */
    synchronized File rotate(String script, String server) throws IOException {
        return rotate(script, server, null, null);
    }

    synchronized File rotate(String script, String server, String scriptName, String networkName) throws IOException {
        File current = file(script, server);
        if (!current.isFile() || current.length() == 0)
            throw new IOException("No journal records to rotate");
        File directory = new File(current.getParentFile(), "archives");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Cannot create journal archive directory");
        File archive = new File(directory, server + "-" +
                System.currentTimeMillis() + "-" + UUID.randomUUID() + ".jsonl");
        // Same filesystem and directory tree: rename before sharing.  No truncate
        // and no deletion; if copying to cache fails, the archive remains intact.
        Files.move(current.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE);
        return copyForSharing(archive, script, server, scriptName, networkName);
    }

    /** Reopen the latest durable archive after an interrupted/aborted share. */
    synchronized File snapshotLastArchive(String script, String server) throws IOException {
        return snapshotLastArchive(script, server, null, null);
    }

    synchronized File snapshotLastArchive(String script, String server, String scriptName, String networkName) throws IOException {
        File directory = new File(file(script, server).getParentFile(), "archives");
        File[] candidates = directory.listFiles((dir, name) ->
                name.startsWith(server + "-") && name.endsWith(".jsonl"));
        if (candidates == null || candidates.length == 0)
            throw new IOException("No previous journal archive");
        java.util.Arrays.sort(candidates, java.util.Comparator.comparing(File::getName));
        File last = candidates[candidates.length - 1];
        return copyForSharing(last, script, server, scriptName, networkName);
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
