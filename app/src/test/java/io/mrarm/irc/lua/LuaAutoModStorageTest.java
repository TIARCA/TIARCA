package io.mrarm.irc.lua;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LuaAutoModStorageTest {
    private static final String SCRIPT="11111111-2222-3333-4444-555555555555";
    private static final String SERVER="22222222-3333-4444-5555-666666666666";
    private static final String INSTANCE="33333333-4444-5555-6666-777777777777";
    private static final long NOW=1797100000L;
    private Context context;
    private File directory;
    private LuaScriptStorage legacy;
    private LuaAutoModStorage db;

    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        directory=new File(context.getCacheDir(),"automod-"+UUID.randomUUID());
        assertTrue(directory.mkdirs());
        legacy=new LuaScriptStorage(directory);
        db=new LuaAutoModStorage(context,directory,legacy);
    }
    @After public void cleanup() {
        db.close();
        File[] files=directory.listFiles();
        if(files!=null)for(File f:files)f.delete();
        directory.delete();
    }
    private static String key(long node) {return SERVER+"/n:"+INSTANCE+":"+node;}
    private static String shard(long node) {
        int n=0;
        for(char c:key(node).toCharArray())n=(n*33+c)%20;
        return String.format(java.util.Locale.ROOT,"v4.s%02d",n);
    }
    private static String row(long node,int level,long at,long epoch) {
        return key(node)+"\t"+level+"\t"+at+"\t"+epoch;
    }
    private static String wire(long node,String ids) {
        return "native|1|0|"+INSTANCE+"|"+node+"|0|"+ids;
    }
    private LuaScriptStorage.Snapshot snap(long node,String ids,long at) throws IOException {
        return db.snapshot(SCRIPT,SERVER,wire(node,ids),at,false);
    }
    private void save(long node,int level,long at,long epoch) throws IOException {
        LuaScriptStorage.Snapshot s=snap(node,Long.toString(node),at);
        assertTrue(db.commit(SCRIPT,s.version,Arrays.asList("store",shard(node),row(node,level,at,epoch))));
    }
    private static String value(LuaScriptStorage.Snapshot s,String key) {
        java.util.List<String> a=s.pairs();
        for(int i=0;i<a.size();i+=2)if(a.get(i).equals(key))return a.get(i+1);
        return null;
    }

    @Test public void moreThanOneFullLegacyShardSurvivesReopenAndOtherWrites() throws Exception {
        String target=shard(1);
        java.util.List<Long> ids=new java.util.ArrayList<>();
        long bytes=0;
        for(long n=1;ids.size()<150;n++) {
            if(!target.equals(shard(n)))continue;
            save(n,1,NOW,1);
            ids.add(n);bytes+=row(n,1,NOW,1).length()+1;
        }
        assertTrue(bytes>8192);
        db.close();
        db=new LuaAutoModStorage(context,directory,legacy);
        for(long n:ids)
            assertEquals(row(n,1,NOW,1),value(snap(n,Long.toString(n),NOW+1),target));
        long first=ids.get(0),last=ids.get(ids.size()-1);
        save(first,3,NOW+2,1);
        assertEquals(row(first,3,NOW+2,1),value(snap(last,first+","+last,NOW+3),target));
        assertEquals(row(last,1,NOW,1),value(snap(last,Long.toString(last),NOW+3),target));
    }

    @Test public void strongestHistoryBeyondFirstSqlBatchRemainsReachable() throws Exception {
        save(1,1,NOW,1);
        save(270,4,NOW+1,1);
        save(269,3,NOW+2,1);
        String ids=java.util.stream.LongStream.rangeClosed(1,270)
                .mapToObj(Long::toString).collect(java.util.stream.Collectors.joining(","));
        LuaScriptStorage.Snapshot selected=snap(1,ids,NOW+3);
        assertEquals(row(270,4,NOW+1,1),value(selected,shard(270)));
        // A later actual-sender sanction must not overwrite the source alias.
        String next=row(1,5,NOW+3,1);
        String payload=shard(1).equals(shard(270))?row(270,4,NOW+1,1)+"\n"+next:next;
        assertTrue(db.commit(SCRIPT,selected.version,Arrays.asList("store",shard(1),payload)));
        assertEquals(row(270,4,NOW+1,1),value(snap(270,"270",NOW+4),shard(270)));
        assertEquals(next,value(snap(1,"1",NOW+4),shard(1)));
    }

    @Test public void oversizedRealComponentProjectsOnlyVerifiedSenderAndHonorsSplit() throws Exception {
        io.mrarm.irc.identity.IdentityArchive archive=io.mrarm.irc.identity.IdentityArchive.get(context);
        archive.clear();
        try {
            long now=System.currentTimeMillis();
            java.util.List<io.mrarm.irc.identity.IdentityRecognition.Event> events=new java.util.ArrayList<>();
            java.util.List<io.mrarm.irc.identity.IdentityRecognition.Sample> samples=new java.util.ArrayList<>();
            for(int i=0;i<70;i++) {
                io.mrarm.irc.identity.IdentityRecognition.Sample sample=new io.mrarm.irc.identity.IdentityRecognition.Sample(
                        io.mrarm.irc.identity.IdentityRecognition.SIMOSNAP,
                        io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Large"+i,"guest","host"+i,"largeAccount",now);
                samples.add(sample);
                events.add(new io.mrarm.irc.identity.IdentityRecognition.Event(sample));
            }
            // AutoMod must resolve live evidence even when passive collection is disabled.
            long generation=io.mrarm.irc.identity.IdentityArchive.generation();
            for(io.mrarm.irc.identity.IdentityRecognition.Event event:events)
                assertTrue(archive.recordLiveRecognition(event,generation));
            long first=archive.findObservationNode(samples.get(0));
            long last=archive.findObservationNode(samples.get(69));
            assertTrue(first>0&&last>0&&first!=last);
            String instance=archive.archiveInstance();
            long seconds=now/1000;
            String lastKey=SERVER+"/n:"+instance+":"+last;
            int h=0;
            for(char c:lastKey.toCharArray())h=(h*33+c)%20;
            String lastShard=String.format(java.util.Locale.ROOT,"v4.s%02d",h);
            String lastRow=lastKey+"\t4\t"+seconds+"\t1";
            String seed="native|1|0|"+instance+"|"+last+"|0|"+last;
            LuaScriptStorage.Snapshot initial=db.snapshot(SCRIPT,SERVER,seed,seconds,false);
            assertTrue(db.commit(SCRIPT,initial.version,Arrays.asList("store",lastShard,lastRow)));
            String[] capture=LuaArchiveIdentity.capture(context,new String[]{"guest","host0","","largeAccount",""},
                    io.mrarm.irc.identity.IdentityRecognition.SIMOSNAP,io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459);
            LuaArchiveIdentity bridge=new LuaArchiveIdentity();
            String wire=bridge.resolve(context,capture,"Large0",seconds);
            assertEquals("4",wire.split("\\|",-1)[5]);
            String firstKey=SERVER+"/n:"+instance+":"+first;
            h=0;
            for(char c:firstKey.toCharArray())h=(h*33+c)%20;
            String firstShard=String.format(java.util.Locale.ROOT,"v4.s%02d",h);
            LuaScriptStorage.Snapshot projected=db.snapshot(SCRIPT,SERVER,wire,seconds+1,false);
            assertEquals(firstKey+"\t4\t"+seconds+"\t1",value(projected,firstShard));
            io.mrarm.irc.identity.IdentityArchive.Evidence edge=archive.related(first,now,64).evidence.get(0);
            archive.suppressKey(first,edge.kind,edge.key,true);
            String separated=bridge.resolve(context,capture,"Large0",seconds);
            assertNull(value(db.snapshot(SCRIPT,SERVER,separated,seconds+2,false),firstShard));
            assertEquals(lastRow,value(db.snapshot(SCRIPT,SERVER,seed,seconds+2,false),lastShard));
        } finally { archive.clear(); }
    }

    @Test public void migratesNativeRowsAndKeepsSettingsWithoutPortableNodeReferences() throws Exception {
        legacy.apply(SCRIPT,"store",shard(1),row(1,2,NOW,1));
        legacy.apply(SCRIPT,"store","v4.allow","allowlist");
        assertEquals(row(1,2,NOW,1),value(snap(1,"1",NOW+1),shard(1)));
        assertTrue(legacy.read(SCRIPT).isEmpty());
        Map<String,String> portable=db.portable(SCRIPT);
        assertEquals("allowlist",portable.get("v4.allow"));
        assertFalse(portable.containsKey(shard(1)));
        db.close();
        db=new LuaAutoModStorage(context,directory,legacy);
        assertEquals(row(1,2,NOW,1),value(snap(1,"1",NOW+2),shard(1)));
    }

    @Test public void rejectsForeignWritesAtomicallyAndHonorsEpochAndExpiry() throws Exception {
        save(1,2,NOW,1);
        LuaScriptStorage.Snapshot s=snap(1,"1",NOW+1);
        try {
            db.commit(SCRIPT,s.version,Arrays.asList("store","v4.allow","changed",
                    "store",shard(2),row(2,5,NOW+1,1)));
            fail("foreign native node accepted");
        } catch(IOException expected) { }
        assertFalse(db.portable(SCRIPT).containsKey("v4.allow"));
        assertNull(value(snap(2,"2",NOW+2),shard(2)));
        String cfg=SERVER+"\t1\tlive\t1\t1\t75\t15\t2\t3\t2\t#room";
        s=db.snapshot(SCRIPT,SERVER,null,NOW+3,false);
        assertTrue(db.commit(SCRIPT,s.version,Arrays.asList("store","v4.cfg",cfg)));
        assertNull(value(snap(1,"1",NOW+4),shard(1)));
        save(1,1,NOW+5,2);
        db.snapshot(SCRIPT,SERVER,null,NOW+86405,true);
        assertNull(value(snap(1,"1",NOW+86405),shard(1)));
        db.remove(SCRIPT);
        assertTrue(db.portable(SCRIPT).isEmpty());
    }
}
