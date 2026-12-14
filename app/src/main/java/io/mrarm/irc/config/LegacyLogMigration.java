package io.mrarm.irc.config;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Startup-only migration; never merge different SQLite trees or overwrite existing logs. */
final class LegacyLogMigration {
    private LegacyLogMigration() {}

    static boolean migrate(File source, File destination) throws IOException {
        source = source.getCanonicalFile();
        destination = destination.getCanonicalFile();
        if (source.equals(destination)) return true;
        if (source.toPath().startsWith(destination.toPath()) ||
                destination.toPath().startsWith(source.toPath()))
            throw new IOException("Overlapping chat-log directories");
        if (!source.exists()) return true;
        ensureDirectory(destination);
        boolean complete = true;
        // A server directory is a unit: DB, WAL and auxiliary files must not
        // be mixed with a different history already present at the destination.
        for (File child : children(source)) {
            File target = new File(destination, child.getName());
            if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                // Stage outside the live chat-log directory, on the same filesystem.
                Path staging = Files.createTempDirectory(destination.getParentFile().toPath(),
                        ".chat-log-migration-");
                try {
                    File payload = staging.resolve("payload").toFile();
                    copyTree(child, payload);
                    Files.move(payload.toPath(), target.toPath());
                } finally {
                    deleteTree(staging.toFile());
                }
            }
            // Also covers restart after publication but before source cleanup.
            // A partial source left by interrupted cleanup must be a byte-identical subset.
            if (containsIdenticalTree(child, target)) {
                deleteTree(child);
            } else {
                complete = false;
            }
        }
        if (complete) Files.delete(source.toPath());
        return complete;
    }

    private static File[] children(File directory) throws IOException {
        rejectLink(directory);
        File[] entries = directory.listFiles();
        if (entries == null) throw new IOException("Cannot list chat-log directory");
        return entries;
    }

    private static void ensureDirectory(File directory) throws IOException {
        rejectLink(directory);
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("Cannot create chat-log directory");
    }

    private static void rejectLink(File file) throws IOException {
        if (Files.isSymbolicLink(file.toPath()))
            throw new IOException("Unexpected symbolic link in chat-log migration");
    }

    private static void copyTree(File source, File target) throws IOException {
        rejectLink(source);
        if (source.isDirectory()) {
            ensureDirectory(target);
            for (File child : children(source)) copyTree(child, new File(target, child.getName()));
        } else {
            if (!source.isFile()) throw new IOException("Unexpected chat-log file type");
            try (InputStream input = new FileInputStream(source);
                 FileOutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            }
        }
    }

    private static boolean containsIdenticalTree(File source, File target) throws IOException {
        rejectLink(source);
        rejectLink(target);
        if (source.isDirectory()) {
            if (!target.isDirectory()) return false;
            for (File child : children(source))
                if (!containsIdenticalTree(child, new File(target, child.getName()))) return false;
            return true;
        }
        if (!source.isFile() || !target.isFile() || source.length() != target.length()) return false;
        try (DataInputStream first = new DataInputStream(new BufferedInputStream(new FileInputStream(source)));
             DataInputStream second = new DataInputStream(new BufferedInputStream(new FileInputStream(target)))) {
            byte[] a = new byte[16384];
            byte[] b = new byte[a.length];
            long remaining = source.length();
            while (remaining > 0) {
                int count = (int) Math.min(remaining, a.length);
                first.readFully(a, 0, count);
                second.readFully(b, 0, count);
                for (int i = 0; i < count; i++)
                    if (a[i] != b[i]) return false;
                remaining -= count;
            }
            return first.read() == -1 && second.read() == -1;
        }
    }

    private static void deleteTree(File file) throws IOException {
        rejectLink(file);
        if (file.isDirectory())
            for (File child : children(file)) deleteTree(child);
        Files.delete(file.toPath());
    }
}
