package io.mrarm.irc.config;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Durable incomplete-restore marker, not a rollback journal. Never reapply
 * a portable backup automatically. Suspend destructive maintenance. */
public final class RestoreSafety {
    private static final String MARKER = "restore-incomplete";
    private static final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();

    private RestoreSafety() {}

    private static File marker(Context context) {
        return new File(context.getFilesDir(), MARKER);
    }

    public static boolean isIncomplete(Context context) {
        File file = marker(context);
        return file.exists() || new File(file.getPath() + ".bak").exists();
    }

    public static boolean shouldWarn(Context context) {
        return !gate.isWriteLocked() && isIncomplete(context);
    }

    /** Nonblocking even when invoked from an archive or storage callback. */
    public static Maintenance tryMaintenance(Context context) {
        if (!gate.readLock().tryLock()) return null;
        if (isIncomplete(context)) {
            gate.readLock().unlock();
            return null;
        }
        return new Maintenance();
    }

    public static final class Maintenance implements AutoCloseable {
        private Maintenance() {}
        @Override public void close() { gate.readLock().unlock(); }
    }

    static Session begin(Context context) throws IOException {
        try {
            gate.writeLock().lockInterruptibly();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for history maintenance", error);
        }
        boolean started = false;
        try {
            BackupManager.writeAtomic(marker(context),
                    "TIARCA restore incomplete\n".getBytes(StandardCharsets.UTF_8));
            started = true;
            return new Session(context);
        } finally {
            if (!started) gate.writeLock().unlock();
        }
    }

    static final class Session implements AutoCloseable {
        private final Context context;
        private Session(Context context) { this.context = context; }

        void complete() throws IOException {
            if (!BackupManager.deleteAtomic(marker(context)))
                throw new IOException("Unable to clear restore recovery marker");
        }

        // Failure or process termination leaves the marker in place.
        @Override public void close() { gate.writeLock().unlock(); }
    }
}
