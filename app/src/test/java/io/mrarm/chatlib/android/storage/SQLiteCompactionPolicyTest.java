package io.mrarm.chatlib.android.storage;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class SQLiteCompactionPolicyTest {
    @Test public void bothThresholdsMustBeSatisfiedStrictly() {
        assertFalse(SQLiteCompactionPolicy.qualifies(4096,10240,2560));
        assertTrue(SQLiteCompactionPolicy.qualifies(4096,10240,2561));
        assertTrue(SQLiteCompactionPolicy.qualifies(4096,8192,2560));
        assertFalse(SQLiteCompactionPolicy.qualifies(4096,8192,2559));
        assertFalse(SQLiteCompactionPolicy.qualifies(4096,20000,3000));
        assertFalse(SQLiteCompactionPolicy.qualifies(4096,1000,999));
        assertFalse(SQLiteCompactionPolicy.qualifies(0,10000,5000));
    }

    @Test public void physicalDatabaseSizeIncludesSidecarsWithoutCreatingFiles() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"size-"+java.util.UUID.randomUUID()+".db");
        String[] suffixes={"","-wal","-shm","-journal"};
        long[] sizes={4096,8192,32768,512};
        try {
            assertEquals(0,SQLiteCompactionPolicy.diskBytes(file));
            assertFalse(file.exists());
            long expected=0;
            for(int i=0;i<suffixes.length;i++) {
                File part=new File(file.getPath()+suffixes[i]);
                try(java.io.RandomAccessFile handle=new java.io.RandomAccessFile(part,"rw")) {
                    handle.setLength(sizes[i]);
                }
                expected+=sizes[i];
                assertEquals(expected,SQLiteCompactionPolicy.diskBytes(file));
            }
        } finally {
            for(String suffix:suffixes)new File(file.getPath()+suffix).delete();
        }
    }

    @Test public void actualFreelistDoesNotCountAsOccupiedAndVacuumPreservesLiveRow() {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"compaction-"+java.util.UUID.randomUUID()+".db");
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,null)) {
            // Exercise manual VACUUM regardless of the platform default
            // auto_vacuum setting and any WAL sidecar.
            db.disableWriteAheadLogging();
            db.execSQL("PRAGMA auto_vacuum=0");
            db.execSQL("VACUUM");
            assertEquals(0,android.database.DatabaseUtils.longForQuery(db,"PRAGMA auto_vacuum",null));
            db.execSQL("CREATE TABLE sample(id INTEGER PRIMARY KEY,body BLOB)");
            db.execSQL("INSERT INTO sample VALUES(1,zeroblob(14*1024*1024))");
            db.execSQL("INSERT INTO sample VALUES(2,zeroblob(4096))");
            long pageSize=android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_size",null);
            long beforePages=android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_count",null);
            db.execSQL("DELETE FROM sample WHERE id=1");
            long free=android.database.DatabaseUtils.longForQuery(db,"PRAGMA freelist_count",null);
            long pages=android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_count",null);
            assertTrue("pageSize="+pageSize+" pages="+pages+" free="+free,
                    SQLiteCompactionPolicy.shouldCompact(db));
            long occupied=SQLiteCompactionPolicy.occupiedBytes(db);
            assertEquals((pages-free)*pageSize,occupied);
            assertTrue(occupied<beforePages*pageSize);
            db.execSQL("VACUUM");
            assertFalse(SQLiteCompactionPolicy.shouldCompact(db));
            assertTrue(android.database.DatabaseUtils.longForQuery(db,"PRAGMA page_count",null)<beforePages);
            assertEquals(4096,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT length(body) FROM sample WHERE id=2",null));
        } finally {SQLiteDatabase.deleteDatabase(file);}
    }
}
