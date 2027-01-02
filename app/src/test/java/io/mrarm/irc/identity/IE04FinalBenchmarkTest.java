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

/** Same sample generator and dataset scales as IE04LegacyBaselineBenchmarkTest. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public final class IE04FinalBenchmarkTest {
    private static long percentile(List<Long> values,double p){Collections.sort(values);return values.get(Math.min(values.size()-1,(int)Math.ceil(p*values.size())-1));}
    @Test public void benchmarkFinalIe2ObservationResolutionAndSqliteFootprint(){
        Context context=ApplicationProvider.getApplicationContext();int[] sizes={1000,10000,50000};
        for(int size:sizes)for(int repetition=1;repetition<=3;repetition++){
            IdentityArchive archive=new IdentityArchive(context);archive.clear();
            IdentityArchiveSettings.setEnabled(context,true);IdentityArchiveSettings.setRetentionDays(context,30);
            List<Long> observed=new ArrayList<>(),resolved=new ArrayList<>();long base=System.currentTimeMillis();
            for(int i=0;i<size;i++){
                IdentityRecognition.Sample sample=new IdentityRecognition.Sample("bench-net",IRCCaseMapping.RFC1459,
                        "nick"+i,"ident"+i,"host"+i+".bench.example","acct"+i,base+i);
                long start=System.nanoTime();
                archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),IdentityArchive.generation());
                observed.add(System.nanoTime()-start);
                start=System.nanoTime();archive.findConsolidatedIdentity(sample,sample.at);resolved.add(System.nanoTime()-start);
            }
            File dbFile=new File(context.getNoBackupFilesDir(),"irc-identities.db");archive.close();
            try(SQLiteDatabase db=SQLiteDatabase.openDatabase(dbFile.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
                try(Cursor ignored=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){while(ignored.moveToNext()){} }
                long before=dbFile.length(),pages=scalar(db,"PRAGMA page_count"),pageSize=scalar(db,"PRAGMA page_size"),free=scalar(db,"PRAGMA freelist_count");
                long identities=scalar(db,"SELECT count(*) FROM ie2_identities"),keys=scalar(db,"SELECT count(*) FROM ie2_recognition_keys"),atoms=scalar(db,"SELECT count(*) FROM ie2_atoms");
                db.execSQL("VACUUM");try(Cursor ignored=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){while(ignored.moveToNext()){} }
                long after=dbFile.length();
                System.out.println("IE04_IE2 size="+size+" rep="+repetition+" identities="+identities+" keys="+keys+" atoms="+atoms+
                        " db_pre_vacuum="+before+" db_post_vacuum="+after+" page_count="+pages+" page_size="+pageSize+" freelist="+free+
                        " observe_p50_ns="+percentile(observed,.50)+" observe_p95_ns="+percentile(observed,.95)+
                        " resolve_p50_ns="+percentile(resolved,.50)+" resolve_p95_ns="+percentile(resolved,.95)+
                        " api_observations="+size+" api_resolutions="+size+" sqlite_statement_count=unavailable");
                try(Cursor c=db.rawQuery("SELECT name,pagetype,count(*)*? FROM dbstat GROUP BY name,pagetype ORDER BY name,pagetype",
                        new String[]{Long.toString(pageSize)})){
                    while(c.moveToNext())System.out.println("IE04_IE2_DBSTAT size="+size+" rep="+repetition+" name="+c.getString(0)+" type="+c.getString(1)+" bytes="+c.getLong(2));
                }catch(RuntimeException unavailable){System.out.println("IE04_IE2_DBSTAT size="+size+" rep="+repetition+" unavailable="+unavailable.getClass().getSimpleName());}
            }
            archive.clear();archive.close();
        }
        IdentityArchiveSettings.setEnabled(context,false);
    }

    /** Same two-endpoint observations under old endpoint namespaces and IEv2.1 NETWORK. */
    @Test public void benchmarkSameLogicalNetworkAcrossTwoEndpoints(){
        Context context=ApplicationProvider.getApplicationContext();int[] sizes={1000,10000,50000};
        for(int size:sizes)for(int repetition=1;repetition<=3;repetition++) {
            runTwoEndpointScenario(context,size,repetition,false);
            runTwoEndpointScenario(context,size,repetition,true);
        }
        IdentityArchiveSettings.setEnabled(context,false);
    }

    private static void runTwoEndpointScenario(Context context,int size,int repetition,boolean stableNetwork) {
        IdentityArchive archive=new IdentityArchive(context);archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);IdentityArchiveSettings.setRetentionDays(context,30);
        List<Long> observed=new ArrayList<>(),resolved=new ArrayList<>();long base=System.currentTimeMillis();
        String hostA="irc-a.benchmark.invalid",hostB="irc-b.benchmark.invalid";
        String networkA=stableNetwork?IdentityRecognition.network("BenchmarkNet"):
                endpointNamespace(hostA,6697);
        String networkB=stableNetwork?IdentityRecognition.network("benchmarknet"):
                endpointNamespace(hostB,6697);
        for(int i=0;i<size;i++)for(String network:new String[]{networkA,networkB}) {
            IdentityRecognition.Sample sample=new IdentityRecognition.Sample(network,IRCCaseMapping.RFC1459,
                    "nick"+i,"ident"+i,"host"+i+".benchmark.invalid","acct"+i,base+(2L*i));
            long start=System.nanoTime();
            archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),IdentityArchive.generation());
            observed.add(System.nanoTime()-start);
            start=System.nanoTime();
            if(archive.findConsolidatedIdentity(sample,sample.at)<=0)throw new AssertionError("identity not resolved");
            resolved.add(System.nanoTime()-start);
        }
        File file=new File(context.getNoBackupFilesDir(),"irc-identities.db");archive.close();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            try(Cursor c=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){while(c.moveToNext()){} }
            long before=file.length();long identities=scalar(db,"SELECT count(*) FROM ie2_identities");
            long keys=scalar(db,"SELECT count(*) FROM ie2_recognition_keys");
            long atoms=scalar(db,"SELECT count(*) FROM ie2_atoms");
            db.execSQL("VACUUM");
            try(Cursor c=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){while(c.moveToNext()){} }
            System.out.println("IE05_ENDPOINT mode="+(stableNetwork?"network":"endpoint")+
                    " size="+size+" rep="+repetition+" observations="+(size*2L)+
                    " identities="+identities+" keys="+keys+" atoms="+atoms+
                    " db_pre_vacuum="+before+" db_post_vacuum="+file.length()+
                    " observe_p50_ns="+percentile(observed,.50)+" observe_p95_ns="+percentile(observed,.95)+
                    " resolve_p50_ns="+percentile(resolved,.50)+" resolve_p95_ns="+percentile(resolved,.95));
            try(Cursor c=db.rawQuery("SELECT name,pagetype,count(*)*? FROM dbstat GROUP BY name,pagetype ORDER BY name,pagetype",
                    new String[]{Long.toString(scalar(db,"PRAGMA page_size"))})) {
                while(c.moveToNext())System.out.println("IE05_ENDPOINT_DBSTAT mode="+(stableNetwork?"network":"endpoint")+
                        " size="+size+" rep="+repetition+" name="+c.getString(0)+" type="+c.getString(1)+" bytes="+c.getLong(2));
            } catch(RuntimeException unavailable) {
                System.out.println("IE05_ENDPOINT_DBSTAT mode="+(stableNetwork?"network":"endpoint")+
                        " size="+size+" rep="+repetition+" unavailable="+unavailable.getClass().getSimpleName());
            }
        }
        archive.clear();archive.close();
    }

    private static String endpointNamespace(String host,int port) {
        String normalized=host.toLowerCase(java.util.Locale.ROOT);
        return "endpoint:"+normalized.length()+":"+normalized+":"+port;
    }
    private static long scalar(SQLiteDatabase db,String sql){try(Cursor c=db.rawQuery(sql,null)){c.moveToFirst();return c.getLong(0);}}
}
