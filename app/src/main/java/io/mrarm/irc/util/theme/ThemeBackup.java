package io.mrarm.irc.util.theme;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Collections;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.mrarm.irc.config.ChatBackgroundSettings;
import io.mrarm.irc.util.DefaultPreferences;

/** Backup the stored preset snapshot, not the current screen's appearance. */
public final class ThemeBackup implements AutoCloseable {
    private static final String METADATA_PREFIX = "themes/theme-";
    private static final String METADATA_SUFFIX = ".json";
    private static final String ASSETS_PREFIX = "themes/assets/";
    private static final String ACTIVE_BACKGROUND = "interface/chat-background";
    private static final String PREVIOUS_DIRECTORY = "themes-restore-previous";
    private static final String PENDING_DIRECTORY = "themes-restore-pending";
    private static final String COMPLETED_DIRECTORY = "themes-restore-completed";
    private static final String REGISTRY_FILE = "preset-ids";
    private static final String IMAGE_MARKER = "background-present";

    private final Context context;
    private final File staging;
    private final File themes;
    private final File background;

    private ThemeBackup(Context context, File staging) throws IOException {
        this.context = context;
        this.staging = staging;
        themes = new File(staging, "themes");
        background = new File(staging, "chat-background");
        if (!themes.mkdir()) throw new IOException("Unable to stage presets");
    }

    private static String metadataPath(UUID uuid) {
        return METADATA_PREFIX + uuid + METADATA_SUFFIX;
    }

    private static String assetPath(UUID uuid, String declared) throws IOException {
        return ASSETS_PREFIX + uuid + "/" +
                ThemeArchive.sanitizeAssetEntry(declared).substring(ThemeArchive.ASSET_PREFIX.length());
    }

    public static void export(Context context, ThemeManager manager, ZipFile zip,
                              ZipParameters params) throws IOException {
        for (ThemeInfo item : new ArrayList<>(manager.getCustomThemes())) {
            byte[] json;
            try (InputStream in = new AtomicFile(manager.getThemePath(item.uuid)).openRead()) {
                json = ThemeArchive.readLimited(in, ThemeArchive.MAX_JSON_BYTES);
            }
            ThemeInfo snapshot = ThemeArchive.readMetadata(new ByteArrayInputStream(json));
            params.setFileNameInZip(metadataPath(item.uuid));
            zip.addStream(new ByteArrayInputStream(json), params);
            int total = 0;
            java.util.List<String> paths = ThemeArchive.getDeclaredAssetPaths(snapshot);
            if (paths.size() + 1 > ThemeArchive.MAX_ENTRIES)
                throw new IOException("Too many preset assets");
            for (String declared : paths) {
                String path = assetPath(item.uuid, declared);
                File asset = new File(context.getFilesDir(), path);
                // Old presets may have a missing asset. Never substitute another preset's image.
                if (!asset.isFile()) continue;
                long length = asset.length();
                if (length > ThemeArchive.MAX_ASSET_BYTES ||
                        total + length > ThemeArchive.MAX_TOTAL_ASSET_BYTES)
                    throw new IOException("Preset assets too large");
                total += (int) length;
                params.setFileNameInZip(path);
                zip.addFile(asset, params);
            }
        }
        if (ChatBackgroundSettings.TYPE_IMAGE.equals(ChatBackgroundSettings.getType(context))
                && ChatBackgroundSettings.hasImage(context)) {
            File image = ChatBackgroundSettings.getImageFile(context);
            if (image.length() > ThemeArchive.MAX_ASSET_BYTES)
                throw new IOException("Background image too large");
            params.setFileNameInZip(ACTIVE_BACKGROUND);
            zip.addFile(image, params);
        }
    }

    /** Validate and stage every declared preset asset before any live settings are modified. */
    public static ThemeBackup prepare(Context context, ZipFile zip) throws IOException {
        File staging = Files.createTempDirectory(context.getNoBackupFilesDir().toPath(),
                "themes-restore-").toFile();
        try {
            ThemeBackup result = new ThemeBackup(context, staging);
            result.read(zip);
            return result;
        } catch (IOException | RuntimeException failure) {
            deleteTree(staging);
            throw failure;
        }
    }

    private void read(ZipFile zip) throws IOException {
        Map<UUID, ThemeInfo> metadata = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (FileHeader header : zip.getFileHeaders()) {
            String name = header.getFileName();
            if (header.isDirectory()) continue;
            if (name.startsWith(METADATA_PREFIX) && name.endsWith(METADATA_SUFFIX)) {
                String id = name.substring(METADATA_PREFIX.length(),
                        name.length() - METADATA_SUFFIX.length());
                UUID uuid;
                try {
                    uuid = UUID.fromString(id);
                    if (!uuid.toString().equals(id)) throw new IllegalArgumentException();
                } catch (IllegalArgumentException failure) {
                    throw new IOException("Invalid preset UUID", failure);
                }
                if (metadata.containsKey(uuid)) throw new IOException("Duplicate preset UUID");
                byte[] json;
                try (InputStream input = zip.getInputStream(header)) {
                    json = ThemeArchive.readLimited(input, ThemeArchive.MAX_JSON_BYTES);
                }
                ThemeInfo info = ThemeArchive.readMetadata(new ByteArrayInputStream(json));
                metadata.put(uuid, info);
                File target = new File(staging, metadataPath(uuid));
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(json);
                    out.getFD().sync();
                }
            } else if (name.startsWith(ASSETS_PREFIX) || ACTIVE_BACKGROUND.equals(name)) {
                if (!seen.add(name)) throw new IOException("Duplicate preset asset");
            }
        }
        for (Map.Entry<UUID, ThemeInfo> entry : metadata.entrySet()) {
            int total = 0;
            java.util.List<String> paths = ThemeArchive.getDeclaredAssetPaths(entry.getValue());
            if (paths.size() + 1 > ThemeArchive.MAX_ENTRIES)
                throw new IOException("Too many preset assets");
            for (String declared : paths) {
                String path = assetPath(entry.getKey(), declared);
                FileHeader header = zip.getFileHeader(path);
                if (header == null) continue;
                total += copy(zip, header, new File(staging, path),
                        Math.min(ThemeArchive.MAX_ASSET_BYTES,
                                ThemeArchive.MAX_TOTAL_ASSET_BYTES - total));
            }
        }
        FileHeader active = zip.getFileHeader(ACTIVE_BACKGROUND);
        if (active != null) copy(zip, active, background, ThemeArchive.MAX_ASSET_BYTES);
    }

    private static int copy(ZipFile zip, FileHeader header, File target, int limit)
            throws IOException {
        if (header.getUncompressedSize() > limit)
            throw new IOException("Preset asset too large");
        File parent = target.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs())
            throw new IOException("Unable to stage preset asset");
        try (InputStream input = zip.getInputStream(header);
             FileOutputStream output = new FileOutputStream(target)) {
            int count = ThemeArchive.copyLimited(input, output, limit);
            output.getFD().sync();
            return count;
        }
    }

    /** Recover the former directory if a process died between the two rename operations. */
    static void recoverPreviousDirectory(File current) throws IOException {
        File previous = new File(current.getParentFile(), PREVIOUS_DIRECTORY);
        if (!previous.exists()) return;
        if (!current.exists()) {
            Files.move(previous.toPath(), current.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } else {
            deleteTree(previous);
        }
    }

    private static File pendingDirectory(Context context) {
        return new File(context.getNoBackupFilesDir(), PENDING_DIRECTORY);
    }

    private static void writeSynced(File target, byte[] bytes) throws IOException {
        try (FileOutputStream output = new FileOutputStream(target)) {
            output.write(bytes);
            output.getFD().sync();
        }
    }

    /** Publish the fully validated local work, not the original backup archive. */
    void publishPending(Set<String> presetIds) throws IOException {
        List<String> ids = new ArrayList<>(presetIds);
        Collections.sort(ids);
        // Keep the intended background type independently of a later retry.
        String type = background.isFile() ? ChatBackgroundSettings.getType(context)
                : ChatBackgroundSettings.TYPE_COLOR;
        StringBuilder manifest = new StringBuilder(type).append('\n');
        for (String id : ids) manifest.append(id).append('\n');
        writeSynced(new File(staging, REGISTRY_FILE),
                manifest.toString().getBytes(StandardCharsets.UTF_8));
        if (background.isFile()) writeSynced(new File(staging, IMAGE_MARKER), new byte[]{1});
        File pending = pendingDirectory(context);
        if (pending.exists()) throw new IOException("Previous preset restore is still pending");
        Files.move(staging.toPath(), pending.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    /** Finish a local, already validated preset/background installation.
     * Each step can be retried after process termination. The old preset
     * directory is retained until the background and registry are committed. */
    public static synchronized void recoverPending(Context context, File current) throws IOException {
        File pending = pendingDirectory(context);
        if (!pending.exists()) {
            recoverPreviousDirectory(current);
            deleteTree(new File(context.getNoBackupFilesDir(), COMPLETED_DIRECTORY));
            return;
        }

        List<String> manifest = Files.readAllLines(new File(pending, REGISTRY_FILE).toPath(),
                StandardCharsets.UTF_8);
        if (manifest.isEmpty() || (!ChatBackgroundSettings.TYPE_COLOR.equals(manifest.get(0))
                && !ChatBackgroundSettings.TYPE_IMAGE.equals(manifest.get(0))))
            throw new IOException("Invalid pending preset restore metadata");
        String type = manifest.get(0);
        Set<String> ids = new HashSet<>();
        try {
            for (int i = 1; i < manifest.size(); i++) {
                String id = manifest.get(i);
                if (!UUID.fromString(id).toString().equals(id))
                    throw new IllegalArgumentException("Invalid preset ID");
                ids.add(id);
            }
        } catch (IllegalArgumentException error) {
            throw new IOException("Invalid pending preset registry", error);
        }

        File previous = new File(current.getParentFile(), PREVIOUS_DIRECTORY);
        File replacement = new File(pending, "themes");
        if (replacement.isDirectory()) {
            if (current.exists()) {
                if (!current.isDirectory() || previous.exists())
                    throw new IOException("Ambiguous pending preset directory");
                Files.move(current.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE);
            }
            Files.move(replacement.toPath(), current.toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
        if (!current.isDirectory() || replacement.exists())
            throw new IOException("Missing installed preset directory");

        File active = ChatBackgroundSettings.getImageFile(context);
        File stagedBackground = new File(pending, "chat-background");
        boolean withImage = new File(pending, IMAGE_MARKER).isFile();
        if (withImage) {
            if (stagedBackground.isFile()) {
                File parent = active.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs())
                    throw new IOException("Unable to restore background directory");
                Files.move(stagedBackground.toPath(), active.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!active.isFile()) throw new IOException("Missing restored background");
        } else if (ChatBackgroundSettings.TYPE_IMAGE.equals(type)) {
            throw new IOException("Missing pending background marker");
        }

        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        Object revision = prefs.getAll().get(ChatBackgroundSettings.PREF_IMAGE_REVISION);
        long next = (revision instanceof Number ? ((Number) revision).longValue() : 0L) + 1;
        if (!prefs.edit().putString(ChatBackgroundSettings.PREF_TYPE, type)
                .putLong(ChatBackgroundSettings.PREF_IMAGE_REVISION, next).commit())
            throw new IOException("Unable to commit restored background preferences");
        if (!withImage) Files.deleteIfExists(active.toPath());
        if (!UserPresetStore.replaceMarkedPresetIds(context, ids))
            throw new IOException("Unable to restore preset registry");
        ChatBackgroundSettings.discardCandidate(context);

        // A separate rename is the completion point. Cleanup can be retried
        // without replaying an already completed appearance installation.
        File completed = new File(context.getNoBackupFilesDir(), COMPLETED_DIRECTORY);
        deleteTree(completed);
        if (completed.exists()) throw new IOException("Unable to clear completed preset restore");
        Files.move(pending.toPath(), completed.toPath(), StandardCopyOption.ATOMIC_MOVE);
        deleteTree(previous);
        deleteTree(completed);
    }

    public void install(ThemeManager manager, Set<String> presetIds) throws IOException {
        synchronized (ThemeBackup.class) {
            recoverPending(context, manager.getThemesDir());
            publishPending(presetIds);
            recoverPending(context, manager.getThemesDir());
        }
        manager.reloadThemes();
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (file.exists() && !file.delete())
            Log.w("ThemeBackup", "Unable to remove staged or previous preset file");
    }

    @Override public void close() {
        deleteTree(staging);
    }
}
