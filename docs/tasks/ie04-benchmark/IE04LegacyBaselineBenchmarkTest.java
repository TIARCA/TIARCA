package io.mrarm.irc.identity;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public final class IE04LegacyBaselineBenchmarkTest {
    private static long percentile(List<Long> values,double p) {
        Collections.sort(values);return values.get(Math.min(values.size()-1,(int)Math.ceil(p*values.size())-1));
    }
    @Test public void benchmarkLegacyObservationResolutionAndSqliteFootprint() {
        Context context=ApplicationProvider.getApplicationContext();
        int[] sizes={1000,10000,50000};
        for(int size:sizes)for(int repetition=1;repetition<=3;repetition++) {
            IdentityArchive archive=new IdentityArchive(context);archive.clear();
            IdentityArchiveSettings.setEnabled(context,true);IdentityArchiveSettings.setRetentionDays(context,30);
            List<Long> observed=new ArrayList<>(),resolved=new ArrayList<>();
            long base=System.currentTimeMillis();
            for(int i=0;i<size;i++) {
                IdentityRecognition.Sample s=new IdentityRecognition.Sample("bench-net",IRCCaseMapping.RFC1459,
                        "nick"+i,"ident"+i,"host"+i+".bench.example","acct"+i,base+i);
                long start=System.nanoTime();
                archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(s)),IdentityArchive.generation());
                observed.add(System.nanoTime()-start);
                start=System.nanoTime();archive.findObservationNode(s);resolved.add(System.nanoTime()-start);
            }
            File dbFile=new File(context.getNoBackupFilesDir(),"irc-identities.db");
            archive.close();
            try(SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
                try(Cursor ignored=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){while(ignored.moveToNext()){} }
                long before=dbFile.length();long pages=scalar(db,"PRAGMA page_count");long pageSize=scalar(db,"PRAGMA page_size");
                long free=scalar(db,"PRAGMA freelist_count");long rows=scalar(db,"SELECT count(*) FROM identities");
                db.execSQL("VACUUM");try(Cursor ignored=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){while(ignored.moveToNext()){} }
                long after=dbFile.length();
                if(size==50000&&repetition==3)try{java.nio.file.Files.copy(dbFile.toPath(),java.nio.file.Paths.get("/workspace/ie04-benchmark/legacy-50000.db"),java.nio.file.StandardCopyOption.REPLACE_EXISTING);}catch(java.io.IOException e){throw new RuntimeException(e);}
                System.out.println("IE04_LEGACY size="+size+" rep="+repetition+" rows="+rows+" db_pre_vacuum="+before+
                        " db_post_vacuum="+after+" page_count="+pages+" page_size="+pageSize+" freelist="+free+
                        " observe_p50_ns="+percentile(observed,.50)+" observe_p95_ns="+percentile(observed,.95)+
                        " resolve_p50_ns="+percentile(resolved,.50)+" resolve_p95_ns="+percentile(resolved,.95));
                try(Cursor c=db.rawQuery("SELECT name,pagetype,count(*)*? FROM dbstat GROUP BY name,pagetype ORDER BY name,pagetype",
                        new String[]{Long.toString(pageSize)})) {
                    while(c.moveToNext())System.out.println("IE04_DBSTAT name="+c.getString(0)+" type="+c.getString(1)+" bytes="+c.getLong(2));
                } catch(RuntimeException unavailable) {System.out.println("IE04_DBSTAT unavailable="+unavailable.getClass().getSimpleName());}
            }
            archive.clear();archive.close();
        }
    }
    private static long scalar(SQLiteDatabase db,String sql) {try(Cursor c=db.rawQuery(sql,null)){c.moveToFirst();return c.getLong(0);}}
}
