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
        return qualifies(pragma(db,"page_size"),pragma(db,"page_count"),pragma(db,"freelist_count"));
    }

    public static long occupiedBytes(SQLiteDatabase db) {
        long pageSize=pragma(db,"page_size"),pages=pragma(db,"page_count"),free=pragma(db,"freelist_count");
        return Math.multiplyExact(pageSize,Math.max(0,pages-free));
    }
}
