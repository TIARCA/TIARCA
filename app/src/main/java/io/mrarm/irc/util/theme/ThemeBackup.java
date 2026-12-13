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
        File staging = Files.createTempDirectory(context.getFilesDir().toPath(),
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

    public void install(ThemeManager manager) throws IOException {
        File current = manager.getThemesDir();
        recoverPreviousDirectory(current);
        File previous = new File(current.getParentFile(), PREVIOUS_DIRECTORY);
        if (previous.exists()) throw new IOException("Unable to clear old preset directory");

        // Keep the previous preset directory until the background replacement
        // succeeds. The existing background is not removed before the swap.
        File active = ChatBackgroundSettings.getImageFile(context);
        if (background.isFile()) {
            File parent = active.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs())
                throw new IOException("Unable to restore background directory");
        }
        if (current.exists())
            Files.move(current.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE);
        boolean installed = false;
        try {
            Files.move(themes.toPath(), current.toPath(), StandardCopyOption.ATOMIC_MOVE);
            installed = true;
            if (background.isFile()) {
                Files.move(background.toPath(), active.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } else {
                if (ChatBackgroundSettings.TYPE_IMAGE.equals(ChatBackgroundSettings.getType(context))
                        && !DefaultPreferences.get(context).edit().putString(ChatBackgroundSettings.PREF_TYPE,
                        ChatBackgroundSettings.TYPE_COLOR).commit())
                    throw new IOException("Unable to restore background preference");
                if (active.exists() && !active.delete())
                    throw new IOException("Unable to remove previous background");
            }
        } catch (IOException failure) {
            try {
                if (installed) Files.move(current.toPath(), themes.toPath(), StandardCopyOption.ATOMIC_MOVE);
                recoverPreviousDirectory(current);
            } catch (IOException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
        ChatBackgroundSettings.discardCandidate(context);
        deleteTree(previous);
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
