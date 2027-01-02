package io.mrarm.irc.config;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Durable pre-restore snapshot marker. Startup recovery restores the snapshot
 * before any application store is opened, while the exclusive gate suspends maintenance. */
public final class RestoreSafety {
    private static final String MARKER = "restore-incomplete";
    private static final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
    private static final ThreadLocal<Boolean> RESTORE_OWNER = ThreadLocal.withInitial(() -> false);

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

    /** True only on the thread that owns the exclusive restore session. */
    public static boolean ownedByCurrentThread() { return RESTORE_OWNER.get(); }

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

    static Session begin(Context context,File recoveryArchive) throws IOException {
        try {
            gate.writeLock().lockInterruptibly();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for history maintenance", error);
        }
        boolean started = false;
        try {
            // Older versions only wrote an incomplete marker and did not keep
            // a rollback archive. Preserve that warning until a user starts a
            // new explicit restore; then atomically replace it with a marker
            // linked to the new, fully committed pre-operation snapshot.
            if(isIncomplete(context)&&recoveryArchive(context)!=null)
                throw new IOException("An interrupted restore requires recovery first");
            String path=recoveryArchive==null?"":recoveryArchive.getCanonicalPath();
            BackupManager.writeAtomic(marker(context),
                    ("TIARCA restore incomplete\n"+path).getBytes(StandardCharsets.UTF_8));
            started = true;
            RESTORE_OWNER.set(true);
            return new Session(context,recoveryArchive);
        } finally {
            if (!started) gate.writeLock().unlock();
        }
    }

    static Session begin(Context context) throws IOException { return begin(context,null); }

    static Session beginRecovery(Context context) throws IOException {
        try {gate.writeLock().lockInterruptibly();}
        catch(InterruptedException error){Thread.currentThread().interrupt();throw new IOException("Interrupted waiting for restore recovery",error);}
        if(!isIncomplete(context)){gate.writeLock().unlock();throw new IOException("No interrupted restore is recorded");}
        RESTORE_OWNER.set(true);return new Session(context,null);
    }

    static File recoveryArchive(Context context) throws IOException {
        File file=marker(context);if(!file.isFile())return null;
        String text;
        try(java.io.InputStream input=new android.util.AtomicFile(file).openRead();
            java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream()) {
            byte[] buffer=new byte[512];int count;while((count=input.read(buffer))!=-1)bytes.write(buffer,0,count);
            text=new String(bytes.toByteArray(),StandardCharsets.UTF_8);
        }
        String prefix="TIARCA restore incomplete\n";
        if(!text.startsWith(prefix)||text.substring(prefix.length()).isEmpty())return null;
        File archive=new File(text.substring(prefix.length())).getCanonicalFile();
        File root=context.getNoBackupFilesDir().getCanonicalFile();
        if(!archive.getPath().startsWith(root.getPath()+File.separator)||!archive.isFile())return null;
        return archive;
    }

    static final class Session implements AutoCloseable {
        private final Context context;
        private final File recoveryArchive;
        private Session(Context context,File recoveryArchive) { this.context = context;this.recoveryArchive=recoveryArchive; }

        void complete() throws IOException {
            File archive=recoveryArchive;
            if(archive==null)archive=recoveryArchive(context);
            if (!BackupManager.deleteAtomic(marker(context)))
                throw new IOException("Unable to clear restore recovery marker");
            if(archive!=null&&!archive.delete())throw new IOException("Unable to clear restore recovery snapshot");
        }

        // Failure or process termination leaves the marker in place.
        @Override public void close() { RESTORE_OWNER.remove(); gate.writeLock().unlock(); }
    }
}
