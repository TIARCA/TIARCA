package io.mrarm.chatlib.android.storage;

import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import io.mrarm.chatlib.android.storage.contract.ChannelDataContract;
import io.mrarm.chatlib.util.SimpleRequestExecutor;

public class SQLiteMiscStorage {

    private static final int CURRENT_VERSION = 2;

    private final SQLiteDatabase database;
    private final SimpleRequestExecutor executor = new SimpleRequestExecutor();
    private Future<Void> closeFuture;

    public SQLiteMiscStorage(File path) {
        SQLiteDatabase opened = SQLiteDatabase.openOrCreateDatabase(path, null);
        try {
            initializeSchema(opened);
        } catch (RuntimeException error) {
            opened.close();
            executor.shutdown();
            throw error;
        }
        database = opened;
    }

    private static void initializeSchema(SQLiteDatabase db) {
        int version = db.getVersion();
        if (version > CURRENT_VERSION)
            throw new IllegalStateException("Unsupported channel metadata database");
        db.beginTransaction();
        try {
            if (version < CURRENT_VERSION) {
                db.execSQL("DROP TABLE IF EXISTS " + ChannelDataContract.ChannelEntry.TABLE_NAME);
            }
            // Also recover a v2 database interrupted after setting the version
            // but before creating the table in the former implementation.
            db.execSQL(ChannelDataContract.ChannelEntry.CREATE_TABLE.replace(
                    "CREATE TABLE ", "CREATE TABLE IF NOT EXISTS "));
            db.setVersion(CURRENT_VERSION);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    synchronized <T> Future<T> queue(Callable<T> task) {
        if (closeFuture != null)
            throw new IllegalStateException("Channel metadata storage closed");
        return executor.queue(task, null, null);
    }

    /** Snapshot channel/topic metadata after prior queued updates have committed. */
    public Future<Void> snapshotTo(File destination) {
        return queue(()->{
            if(destination.exists()&&!destination.delete())throw new java.io.IOException("Cannot replace staged channel metadata");
            SQLiteDatabase staged=SQLiteDatabase.openOrCreateDatabase(destination,null);
            try {
                staged.execSQL(ChannelDataContract.ChannelEntry.CREATE_TABLE);
                staged.setVersion(CURRENT_VERSION);
            } finally {staged.close();}
            database.execSQL("ATTACH DATABASE ? AS backup_stage",new Object[]{destination.getAbsolutePath()});
            try {
                database.beginTransaction();
                try {
                    database.execSQL("INSERT INTO backup_stage.channel_data SELECT * FROM main.channel_data");
                    database.setTransactionSuccessful();
                } finally {database.endTransaction();}
            } finally {database.execSQL("DETACH DATABASE backup_stage");}
            return null;
        });
    }

    /** Merge topic rows; local values win duplicate channel keys. */
    public Future<Void> mergeFrom(File source,boolean replace) {
        return queue(()->{
            database.execSQL("ATTACH DATABASE ? AS backup_stage",new Object[]{source.getAbsolutePath()});
            try {
                database.beginTransaction();
                try {
                    if(replace)database.delete(ChannelDataContract.ChannelEntry.TABLE_NAME,null,null);
                    database.execSQL((replace?"INSERT OR REPLACE":"INSERT OR IGNORE")
                            +" INTO main.channel_data SELECT * FROM backup_stage.channel_data");
                    database.setTransactionSuccessful();
                } finally {database.endTransaction();}
            } finally {database.execSQL("DETACH DATABASE backup_stage");}
            return null;
        });
    }

    public Future<Void> clearChannelMetadata() {
        return queue(()->{database.delete(ChannelDataContract.ChannelEntry.TABLE_NAME,null,null);return null;});
    }

    public void close() {
        Future<Void> completion;
        synchronized (this) {
            if (closeFuture == null) {
                closeFuture = executor.queue(() -> {
                    database.close();
                    return null;
                }, null, null);
                executor.shutdown();
            }
            completion = closeFuture;
        }
        try {
            completion.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted closing channel metadata", interrupted);
        } catch (ExecutionException failed) {
            throw new IllegalStateException("Unable to close channel metadata", failed.getCause());
        }
    }

    SQLiteDatabase getDatabase() {
        return database;
    }
}
