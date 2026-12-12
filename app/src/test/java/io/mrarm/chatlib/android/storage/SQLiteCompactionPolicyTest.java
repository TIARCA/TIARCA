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

    @Test public void actualFreelistDoesNotCountAsOccupiedAndVacuumPreservesLiveRow() {
        Context context=ApplicationProvider.getApplicationContext();
        File file=new File(context.getCacheDir(),"compaction-"+java.util.UUID.randomUUID()+".db");
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,null)) {
            db.execSQL("CREATE TABLE sample(id INTEGER PRIMARY KEY,body BLOB)");
            db.execSQL("INSERT INTO sample VALUES(1,zeroblob(14*1024*1024))");
            db.execSQL("INSERT INTO sample VALUES(2,zeroblob(4096))");
            long before=file.length();
            db.execSQL("DELETE FROM sample WHERE id=1");
            assertTrue(SQLiteCompactionPolicy.shouldCompact(db));
            long occupied=SQLiteCompactionPolicy.occupiedBytes(db);
            assertTrue(occupied<before);
            db.execSQL("VACUUM");
            assertFalse(SQLiteCompactionPolicy.shouldCompact(db));
            assertTrue(file.length()<before);
            assertEquals(4096,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT length(body) FROM sample WHERE id=2",null));
        } finally {SQLiteDatabase.deleteDatabase(file);}
    }
}
