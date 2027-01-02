package io.mrarm.irc.util;

import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;

/** Shared file operations for configuration, themes and Lua persistence. */
public final class FilePersistence {
    private FilePersistence() {}

    public static void writeAtomic(AtomicFile file, byte[] data) throws IOException {
        FileOutputStream out = file.startWrite();
        try {
            out.write(data);
            out.getFD().sync();
            file.finishWrite(out);
        } catch (IOException | RuntimeException error) {
            file.failWrite(out);
            throw error;
        }
        // AtomicFile can log a failed rename without throwing. Compare the
        // committed bytes with bounded scratch memory, including trailing bytes.
        try (DataInputStream input = new DataInputStream(file.openRead())) {
            byte[] buffer = new byte[Math.min(8192, data.length)];
            for (int offset = 0; offset < data.length;) {
                int count = Math.min(buffer.length, data.length - offset);
                input.readFully(buffer, 0, count);
                for (int i = 0; i < count; i++)
                    if (buffer[i] != data[offset + i])
                        throw new IOException("Atomic replacement verification failed");
                offset += count;
            }
            if (input.read() != -1) throw new IOException("Atomic replacement verification failed");
        }
    }

    /** For files not yet published by the caller's staging operation. */
    public static void writeSynced(File file, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
            out.getFD().sync();
        }
    }

    public static byte[] readLimited(InputStream input, int limit, int bufferSize, String error)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        copyLimited(input, output, limit, bufferSize, error);
        return output.toByteArray();
    }

    public static long copyLimited(InputStream input, OutputStream output, long limit,
                                   int bufferSize, String error) throws IOException {
        if (limit < 0) throw new IOException(error);
        byte[] buffer = new byte[bufferSize];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count == 0) {
                int value = input.read();
                if (value == -1) break;
                buffer[0] = (byte) value;
                count = 1;
            }
            if (count > limit - total) throw new IOException(error);
            output.write(buffer, 0, count);
            total += count;
        }
        return total;
    }
    /** Stream bounded data to a sibling file, then publish only synced bytes.
     * Failure before rename leaves the previous destination intact. */
    public static void replaceStream(File destination,InputStream input,long limit,String error) throws IOException {
        ensureParent(destination);
        File temp=File.createTempFile("asset-",".tmp",destination.getParentFile());
        try {
            try(FileOutputStream output=new FileOutputStream(temp)) {
                copyLimited(input,output,limit,16384,error);
                output.getFD().sync();
            }
            Files.move(temp.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {temp.delete();}
    }

    public static void ensureParent(File destination) throws IOException {
        File parent=destination.getParentFile();
        if(parent!=null&&!parent.isDirectory()&&!parent.mkdirs())
            throw new IOException("Unable to create destination directory");
    }

    public static void deleteTree(File path) throws IOException {
        if (Files.isDirectory(path.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            File[] children = path.listFiles();
            if (children == null) throw new IOException("Cannot list recovery directory");
            for (File child : children) deleteTree(child);
        }
        Files.deleteIfExists(path.toPath());
    }

    public static void cleanupTree(File path) {
        try {
            deleteTree(path);
        } catch (IOException failure) {
            android.util.Log.w("FilePersistence", "Recovery cleanup deferred", failure);
        }
    }
}
