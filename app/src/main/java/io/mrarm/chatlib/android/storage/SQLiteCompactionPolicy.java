package io.mrarm.chatlib.android.storage;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;

/** Shared worker-only policy for the identity archive and daily chat databases. */
public final class SQLiteCompactionPolicy {
    private static final long MIN_RECOVERABLE_BYTES=10L*1024*1024;
    private SQLiteCompactionPolicy() {}

    public static boolean qualifies(long pageSize,long pageCount,long freePages) {
        if(pageSize<=0||pageCount<=0||freePages<=0||freePages>pageCount)return false;
        // Strictly more than 25 percent and at least 10 MiB.
        return freePages>pageCount/4
                &&freePages>=(MIN_RECOVERABLE_BYTES-1)/pageSize+1;
    }

    private static long pragma(SQLiteDatabase db,String name) {
        return DatabaseUtils.longForQuery(db,"PRAGMA "+name,null);
    }

    public static boolean shouldCompact(SQLiteDatabase db) {
        if(db.inTransaction())return false;
        long pageSize=pragma(db,"page_size"),pages=pragma(db,"page_count"),free=pragma(db,"freelist_count");
        if(!qualifies(pageSize,pages,free))return false;
        // SQLite VACUUM can require up to twice the original database size
        // in free disk space. Keep reusable pages if the temporary copy will not fit.
        java.io.File file=new java.io.File(db.getPath());
        java.io.File directory=file.getParentFile();
        if(directory==null||directory.getUsableSpace()/2<Math.multiplyExact(pageSize,pages)) {
            android.util.Log.w("SQLiteCompaction","Compaction deferred: insufficient temporary disk space");
            return false;
        }
        return true;
    }

    /** Worker-only: reclaim reusable pages without changing the live rows.
     * A large WAL is also eligible for truncation at an idle maintenance point.
     */
    public static boolean compactIfNeeded(SQLiteDatabase db) {
        if (db.inTransaction()) return false;
        boolean compacted=shouldCompact(db);
        if (compacted) db.execSQL("VACUUM");
        if (db.isWriteAheadLoggingEnabled() &&
                (compacted || new java.io.File(db.getPath()+"-wal").length()>=MIN_RECOVERABLE_BYTES)) {
            try (android.database.Cursor c=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)) {
                if(c.moveToFirst() && c.getInt(0)!=0)
                    android.util.Log.w("SQLiteCompaction","WAL truncation deferred: database busy");
            } catch(android.database.sqlite.SQLiteException e) {
                android.util.Log.w("SQLiteCompaction","WAL truncation deferred",e);
            }
        }
        return compacted;
    }

    /** File lengths, including reusable database pages and temporary sidecars.
     * Does not open, checkpoint or create the database. */
    public static long diskBytes(java.io.File file) {
        long size=file.length();
        for(String suffix:new String[]{"-wal","-shm","-journal"})
            size+=new java.io.File(file.getPath()+suffix).length();
        return size;
    }

    public static long occupiedBytes(SQLiteDatabase db) {
        long pageSize=pragma(db,"page_size"),pages=pragma(db,"page_count"),free=pragma(db,"freelist_count");
        return Math.multiplyExact(pageSize,Math.max(0,pages-free));
    }
}
