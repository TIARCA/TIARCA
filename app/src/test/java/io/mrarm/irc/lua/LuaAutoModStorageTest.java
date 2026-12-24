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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
    private static final String INF=LuaAutoModStorage.INFRACTION, RECORD=LuaAutoModStorage.RECORD_INFRACTION;
    private static String inf(int level,long at){return level+","+at;}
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
    /** Write an actual historical JSON fixture, never via the current SQL writer. */
    private void legacyWrite(String script,String op,String key,String value) throws IOException {
        Map<String,String> before=legacy.read(script);
        byte[] data=LuaScriptStorage.encode(LuaStorageQuota.apply(before,Arrays.asList(op,key,value)));
        java.nio.file.Files.write(new File(directory,script+".state.json").toPath(),data);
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
        return db.snapshot(SCRIPT,SERVER,wire(node,ids),at,false,null,null,null);
    }
    private void save(long node,int level,long at,long epoch) throws IOException {
        LuaScriptStorage.Snapshot s=snap(node,Long.toString(node),at);
        assertTrue(db.commit(SCRIPT,s.version,Arrays.asList("store",RECORD,Integer.toString(level)),null));
    }
    private static String value(LuaScriptStorage.Snapshot s,String key) {
        java.util.List<String> a=s.pairs();
        for(int i=0;i<a.size();i+=2)if(a.get(i).equals(key))return a.get(i+1);
        return null;
    }

    @Test public void ordinaryStorageCommitsReceiptWithMutationAndNoop() throws Exception {
        LuaScriptStorage.Snapshot before=db.snapshot(SCRIPT);
        LuaScriptStorage.Snapshot after=db.applyBatch(SCRIPT,before.version,Arrays.asList("store","count","1"),"s:1");
        assertEquals("1",value(after,"count"));
        assertTrue(db.inboxAcked(SCRIPT,"s:1"));
        assertEquals(after.version,db.applyBatch(SCRIPT,after.version,java.util.Collections.emptyList(),"s:2").version);
        assertTrue(db.inboxAcked(SCRIPT,"s:2"));
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertTrue(db.inboxAcked(SCRIPT,"s:2"));
        LuaScriptStorage.Snapshot reopened=db.snapshot(SCRIPT);
        assertEquals("1",value(reopened,"count"));
        try {
            db.applyBatch(SCRIPT,reopened.version,Arrays.asList("store","count","2"),"s:2");
            fail("Receipt must prevent duplicate mutation");
        } catch(IOException expected) {}
        assertEquals("1",value(db.snapshot(SCRIPT),"count"));
    }

    @Test public void admissionUsesCommittedChannelsAndMotorSettings() throws Exception {
        assertFalse(db.observationAllowed(SCRIPT,SERVER,"#room"));
        preference(SERVER,LuaAutoModConfig.ADD,"#room");
        assertTrue(db.observationAllowed(SCRIPT,SERVER,"#ROOM"));
        assertFalse(db.observationAllowed(SCRIPT,SERVER,"#other"));
        preference(SERVER,LuaAutoModConfig.WRITE,SERVER+"\t0\t1\t1\t1\t0\t0");
        assertFalse(db.observationAllowed(SCRIPT,SERVER,"#room"));
        preference(SERVER,LuaAutoModConfig.WRITE,SERVER+"\t1\t1\t0\t0\t0\t0");
        assertFalse(db.observationAllowed(SCRIPT,SERVER,"#room"));
    }

    @Test public void liveDefaultsAndEditableWhitelistSurviveBackupAndReopen() throws Exception {
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"MICAELA");
        assertEquals(SERVER+"\t1\t1\t1\t1\t0\t0",value(state,LuaAutoModConfig.CONFIG));
        assertEquals("0",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,"mod whitelist list",null);
        assertTrue(value(state,LuaAutoModConfig.LIST).contains("micaela ("+SERVER+"|micaela)"));
        preference(SERVER,LuaAutoModConfig.DISALLOW,"micaela");
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertEquals("0",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"micaela"),LuaAutoModConfig.EXEMPT));
        java.io.ByteArrayOutputStream exported=new java.io.ByteArrayOutputStream();
        db.exportConfig(SCRIPT,exported);
        db.remove(SCRIPT);
        db.restoreConfig(SCRIPT,new java.io.ByteArrayInputStream(exported.toByteArray()));
        assertEquals("0",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"micaela"),LuaAutoModConfig.EXEMPT));
        db.remove(SCRIPT);
        assertEquals("1",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"micaela"),LuaAutoModConfig.EXEMPT));
    }

    @Test public void schemaTenMaterializesDefaultAccountWithoutChangingSavedSettings() throws Exception {
        preference(SERVER,LuaAutoModConfig.WRITE,SERVER+"\t0\t2\t0\t1\t123\t456");
        preference(SERVER,LuaAutoModConfig.ALLOW,"acct\talias");
        preference(SERVER,LuaAutoModConfig.DISALLOW,"micaela");
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.execSQL("DROP TABLE IF EXISTS repetition_groups");
        raw.execSQL("DROP TABLE IF EXISTS conversation_credit");
        raw.setVersion(10);db.close();db=new LuaAutoModStorage(context,directory,legacy);
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,"micaela");
        assertEquals(SERVER+"\t0\t2\t0\t1\t123\t456",value(state,LuaAutoModConfig.CONFIG));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        assertEquals("1",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,"acct"),LuaAutoModConfig.EXEMPT));
    }

    @Test public void compactEventPreferencesMatchCommandProjectionAndObserveChanges() throws Exception {
        LuaScriptStorage.Snapshot defaults=db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"ACCT");
        assertEquals("0",value(defaults,LuaAutoModConfig.CHANNEL));
        assertEquals("0",value(defaults,LuaAutoModConfig.EXEMPT));
        preference(SERVER,LuaAutoModConfig.WRITE,SERVER+"\t1\t2\t1\t1\t0\t0");
        preference(SERVER,LuaAutoModConfig.ADD,"#room");
        preference(SERVER,LuaAutoModConfig.ALLOW,"acct\talias");
        LuaScriptStorage.Snapshot live=db.snapshot(SCRIPT,SERVER,wire(1,"1"),NOW,false,"#ROOM",null,"ACCT");
        LuaScriptStorage.Snapshot command=db.snapshot(SCRIPT,SERVER,wire(1,"1"),NOW,false,"#ROOM","mod stato","ACCT");
        for(String key:Arrays.asList(LuaAutoModConfig.CONFIG,LuaAutoModConfig.CHANNEL,LuaAutoModConfig.EXEMPT,INF))
            assertEquals(value(command,key),value(live,key));
        assertEquals("1",value(live,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(live,LuaAutoModConfig.EXEMPT));
        assertEquals("0",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"*"),LuaAutoModConfig.EXEMPT));
        preference(SERVER,LuaAutoModConfig.DROP,"#room");
        preference(SERVER,LuaAutoModConfig.DISALLOW,"alias");
        LuaScriptStorage.Snapshot changed=db.snapshot(SCRIPT,SERVER,null,NOW,false,"#room",null,"acct");
        assertEquals("0",value(changed,LuaAutoModConfig.CHANNEL));
        assertEquals("0",value(changed,LuaAutoModConfig.EXEMPT));
    }

    @Test public void migrationMemoIsClearedOnRemovalAndReopen() throws Exception {
        legacyWrite(SCRIPT,"store","custom","first");
        assertEquals("first",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null),"custom"));
        assertTrue(legacy.read(SCRIPT).isEmpty());
        db.remove(SCRIPT);
        legacyWrite(SCRIPT,"store","custom","second");
        assertEquals("second",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null),"custom"));
        db.close();
        // Recreate a leftover from a previously committed migration: the
        // durable marker still prevents a stale state from being imported.
        legacyWrite(SCRIPT,"store","custom","stale");
        assertEquals("second",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null),"custom"));
        assertTrue(legacy.read(SCRIPT).isEmpty());
        db.clearAll();
        legacyWrite(SCRIPT,"store","custom","third");
        assertEquals("third",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null),"custom"));
    }

    @Test public void identicalPayloadNeverReusesDecisionRevisionAndSettingsFollowCommit() throws Exception {
        LuaScriptStorage.Snapshot first=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null);
        LuaScriptStorage.Snapshot next=db.snapshot(SCRIPT,SERVER,null,NOW+1,false,null,null,null);
        assertTrue(next.version>first.version);
        assertSame(first,next.payload(first));
        try {
            db.commit(SCRIPT,first.version,Arrays.asList("store","custom","stale"),null);
            fail("Transport revision authorized an obsolete decision");
        } catch(IOException expected) { }
        // Rejecting an obsolete callback must not discard the current decision.
        assertTrue(db.commit(SCRIPT,next.version,Arrays.asList("store","custom","new"),null));
        LuaScriptStorage.Snapshot changed=db.snapshot(SCRIPT,SERVER,null,NOW+3,false,null,null,null);
        assertEquals("new",value(changed,"custom"));
        assertSame(changed,changed.payload(first));
        try {
            db.commit(SCRIPT,changed.version,Arrays.asList("store","custom","rollback","store",RECORD,"5"),null);
            fail("Unverified infraction accepted");
        } catch(IOException expected) { }
        LuaScriptStorage.Snapshot retained=db.snapshot(SCRIPT,SERVER,null,NOW+4,false,null,null,null);
        assertEquals("new",value(retained,"custom"));
        assertSame(changed,retained.payload(changed));
        db.commit(SCRIPT,retained.version,Arrays.asList("erase","custom","1"),null);
        assertFalse(db.portable(SCRIPT).containsKey("custom"));
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertFalse(db.portable(SCRIPT).containsKey("custom"));
    }

    @Test public void restoreInvalidatesPendingDecisionAndPreservesCurrentHistory() throws Exception {
        save(1,2,NOW,1);
        java.io.ByteArrayOutputStream backup=new java.io.ByteArrayOutputStream();
        db.exportConfig(SCRIPT,backup);
        LuaScriptStorage.Snapshot state=snap(1,"1",NOW+1);
        db.restoreConfig(SCRIPT,new java.io.ByteArrayInputStream(backup.toByteArray()));
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"5"),null);
            fail("Pre-restore decision accepted");
        } catch(IOException expected) { }
        assertEquals(inf(2,NOW),value(snap(1,"1",NOW+2),INF));
    }

    @Test public void inboxReceiptCommitsWithDecisionAndRejectsDuplicateAfterReopen() throws Exception {
        String source="11111111-2222-3333-4444-555555555555:1";
        LuaScriptStorage.Snapshot state=snap(1,"1",NOW);
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",shard(2),row(2,2,NOW,1)),source);
            fail("Foreign infraction accepted");
        } catch(IOException expected) { }
        assertFalse(db.inboxAcked(SCRIPT,source));
        state=snap(1,"1",NOW);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"1"),source));
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertTrue(db.inboxAcked(SCRIPT,source));
        state=snap(1,"1",NOW+1);
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"2"),source);
            fail("Committed message replayed");
        } catch(IOException expected) { }
        assertEquals(inf(1,NOW),value(snap(1,"1",NOW+2),INF));
        assertFalse(db.inboxAcked(SCRIPT,"other:1"));
        state=snap(1,"1",NOW+3);
        assertFalse(db.commit(SCRIPT,state.version,java.util.Collections.emptyList(),source+"0"));
        assertTrue(db.inboxAcked(SCRIPT,source+"0")); // No-op callbacks are acknowledged too.
        assertTrue(db.inboxAcked(SCRIPT,source)); // Earlier pending receipts remain independently identifiable.
        assertTrue(db.inboxAcked(SCRIPT,source+"0"));
    }

    @Test public void recoveredSpoolSeparatesCommittedAndUnprocessedEvents() throws Exception {
        File spoolFile=new File(directory,"inbox.sqlite");
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,spoolFile);
        String session="44444444-5555-6666-7777-888888888888";
        String[] sender={"ident","host","","account","","network","RFC1459","1","scope"};
        try {
            long committed=inbox.add(session,SCRIPT,"hash",SERVER,"#room","Nick","first",session+":1",NOW,0,0,new LuaAutoModInbox.Payload("message","normal","","","",sender,0),"",0,0);
            long pending=inbox.add(session,SCRIPT,"hash",SERVER,"#room","Nick","second",session+":2",NOW+1,0,0,new LuaAutoModInbox.Payload("message","normal","","","",sender,0),"",0,0);
            LuaScriptStorage.Snapshot state=snap(1,"1",NOW);
            db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"1"),session+":1");
            // Simulate interruption after committing a decision, but before deleting
            // the spool row or delivering any effects.
            inbox.close();db.close();
            inbox=new LuaAutoModInbox(context,spoolFile);
            db=new LuaAutoModStorage(context,directory,legacy);
            assertEquals(2,inbox.count());
            LuaAutoModInbox.Row first=inbox.first(SCRIPT);
            assertEquals(committed,first.id);assertTrue(db.inboxAcked(SCRIPT,first.source));
            assertTrue(inbox.remove(first.id));
            db.retireInboxReceipt(SCRIPT,first.source);
            LuaAutoModInbox.Row second=inbox.first(SCRIPT);
            assertEquals(pending,second.id);assertFalse(db.inboxAcked(SCRIPT,second.source));
            assertEquals("second",second.payload().text);
            assertEquals(inf(1,NOW),value(snap(1,"1",NOW+2),INF));
            state=snap(1,"1",NOW+2);
            db.commit(SCRIPT,state.version,java.util.Collections.emptyList(),second.source);
            assertTrue(db.inboxAcked(SCRIPT,second.source));
            db.flushBufferedSamples();
            assertFalse(db.inboxAcked(SCRIPT,first.source));
            assertTrue(db.inboxAcked(SCRIPT,second.source));
        } finally {inbox.close();}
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
            assertEquals(inf(1,NOW),value(snap(n,Long.toString(n),NOW+1),INF));
        long first=ids.get(0),last=ids.get(ids.size()-1);
        save(first,3,NOW+2,1);
        assertEquals(inf(3,NOW+2),value(snap(last,first+","+last,NOW+3),INF));
        assertEquals(inf(1,NOW),value(snap(last,Long.toString(last),NOW+3),INF));
    }

    private LuaScriptStorage.Snapshot sample(long node,String ids,long at,String channel,String description)
            throws IOException {
        LuaScriptStorage.Snapshot initial=db.snapshot(SCRIPT,SERVER,wire(node,ids),at,false,channel,null,null);
        return db.prepareSamples(SCRIPT,initial.version,channel,description);
    }
    private long[] statistics(LuaScriptStorage.Snapshot snapshot) {
        String raw=value(snapshot,LuaAutoModSamples.RESULT);
        assertNotNull(raw);
        return Arrays.stream(raw.split(",")).mapToLong(Long::parseLong).toArray();
    }
    private void sampleCommit(LuaScriptStorage.Snapshot snapshot,String result) throws IOException {
        db.commit(SCRIPT,snapshot.version,Arrays.asList("store",LuaAutoModSamples.DONE,result),null);
    }
    // Same exact/ad hash; B2/C enabled; no conversation, no family form.
    private static final String AD="1,123,456,0,1,0,0,0,0,0,1,1";
    private static final String TALK="1,789,0,3,0,0,0,1,0,0,1,1";

    @Test public void bufferedSamplesRemainVisibleAcrossCacheEvictionAndFlush() throws Exception {
        long[] counters=db.performanceCounters();
        LuaScriptStorage.Snapshot first=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,first.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"session:1"));
        assertTrue(db.hasBufferedSamples());
        assertTrue(db.inboxAcked(SCRIPT,"session:1"));
        try(android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT count(*) FROM samples",null)) {
            assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0));
        }
        // Evict the initial cache entry: a cold lookup must include the buffered row.
        for(int i=2;i<=40;i++)sample(i,Integer.toString(i),NOW+1,"#room",AD);
        long[] before=statistics(sample(1,"1",NOW+301,"#room",AD));
        assertEquals(2,before[0]);
        db.flushBufferedSamples();
        assertFalse(db.hasBufferedSamples());
        long[] after=db.performanceCounters();
        assertEquals(1,after[0]-counters[0]);assertEquals(1,after[1]-counters[1]);
        assertEquals(1,after[2]-counters[2]);assertEquals(0,after[3]-counters[3]);
        assertTrue(db.inboxAcked(SCRIPT,"session:1"));
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertArrayEquals(before,statistics(sample(1,"1",NOW+301,"#room",AD)));
        try(android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT count(*) FROM samples",null)) {
            assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));
        }
    }

    @Test public void sanctionPersistsBufferedSamplesBeforeInfraction() throws Exception {
        LuaScriptStorage.Snapshot first=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,first.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"session:1"));
        LuaScriptStorage.Snapshot next=sample(1,"1",NOW+301,"#room",AD);
        assertTrue(db.commit(SCRIPT,next.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0",
                "store",RECORD,"1"),"session:2"));
        assertFalse(db.hasBufferedSamples());
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertEquals(inf(1,NOW+301),value(snap(1,"1",NOW+302),INF));
        assertEquals(3,statistics(sample(1,"1",NOW+602,"#room",AD))[0]);
    }

    @Test public void failedFlushKeepsSamplesVisibleAndRetriesAfterRollback() throws Exception {
        LuaScriptStorage.Snapshot first=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,first.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"session:1"));
        android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
        sql.execSQL("CREATE TRIGGER fail_sample BEFORE INSERT ON samples BEGIN SELECT RAISE(ABORT,'test failure'); END");
        try {db.flushBufferedSamples();fail("Expected rollback");} catch(IOException expected) {}
        assertTrue(db.hasBufferedSamples());assertTrue(db.inboxAcked(SCRIPT,"session:1"));
        assertEquals(2,statistics(sample(1,"1",NOW+301,"#room",AD))[0]);
        sql.execSQL("DROP TRIGGER fail_sample");db.flushBufferedSamples();
        assertFalse(db.hasBufferedSamples());
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertEquals(2,statistics(sample(1,"1",NOW+301,"#room",AD))[0]);
    }

    @Test public void closeFlushesBufferedSamples() throws Exception {
        LuaScriptStorage.Snapshot first=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,first.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"session:1"));
        assertTrue(db.hasBufferedSamples());
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertTrue(db.inboxAcked(SCRIPT,"session:1"));
        assertEquals(2,statistics(sample(1,"1",NOW+301,"#room",AD))[0]);
    }

    @Test public void cachedSamplesMatchReopenedDatabaseAcrossComponentsAndTime() throws Exception {
        sampleCommit(sample(1,"1",NOW,"#room",AD),"0,0");
        sampleCommit(sample(2,"2",NOW+1,"#room",AD),"0,0");
        long[] first=statistics(sample(1,"1,2",NOW+2,"#room",AD));
        sampleCommit(sample(2,"2",NOW+3,"#room",TALK),"0,0");
        long[] cached=statistics(sample(1,"1,2",NOW+4,"#room",AD));
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertArrayEquals(cached,statistics(sample(1,"1,2",NOW+4,"#room",AD)));
        long[] earlier=statistics(sample(1,"1,2",NOW+1,"#room",AD));
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertArrayEquals(earlier,statistics(sample(1,"1,2",NOW+1,"#room",AD)));
        assertNotEquals(first[1],cached[1]);
    }

    @Test public void slowSamplesAreDurableBeyondBothFormerCapacityLimits() throws Exception {
        for(int i=1;i<=180;i++) {
            LuaScriptStorage.Snapshot projected=sample(i,Integer.toString(i),NOW,"#room",AD);
            assertEquals(1,statistics(projected)[0]);
            sampleCommit(projected,"0,0");
        }
        for(int i=0;i<20;i++)sampleCommit(sample(180,"180",NOW+1+i,"#room",TALK),"0,0");
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        for(int i=1;i<=180;i++) {
            long[] stats=statistics(sample(i,Integer.toString(i),NOW+301,"#room",AD));
            assertEquals("All identities retain their first sample",2,stats[0]);
            assertEquals(i==180?22:2,stats[1]);
            assertEquals(i==180?1:0,stats[3]);
        }
        assertEquals(1,statistics(sample(180,"180",NOW+301,"#another",AD))[1]);
        // Same instant and fingerprint are deduplicated.
        LuaScriptStorage.Snapshot projected=sample(1,"1",NOW,"#room",AD);
        assertEquals(1,statistics(projected)[12]);
        sampleCommit(projected,"0,0");
        assertEquals(2,statistics(sample(1,"1",NOW+300,"#room",AD))[0]);
    }

    @Test public void sampleTransactionRollbackEpochAndExpiry() throws Exception {
        LuaScriptStorage.Snapshot prepared=sample(1,"1",NOW,"#room",AD);
        try {
            db.commit(SCRIPT,prepared.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0",
                    "store",shard(2),row(2,4,NOW,1)),null);
            fail("Foreign infraction accepted");
        } catch(IOException expected) { }
        assertEquals(1,statistics(sample(1,"1",NOW+1,"#room",AD))[0]);
        prepared=sample(1,"1",NOW+2,"#room",AD);
        try {
            db.commit(SCRIPT,prepared.version,Arrays.asList("store","v4.allow","changed"),null);
            fail("Missing completion accepted");
        } catch(IOException expected) { }
        assertFalse(db.portable(SCRIPT).containsKey("v4.allow"));
        sampleCommit(sample(1,"1",NOW+3,"#room",AD),"0,0");
        sampleCommit(sample(1,"1",NOW+303,"#room",AD),"0,0");
        prepared=sample(1,"1",NOW+603,"#room",AD);
        assertEquals(3,statistics(prepared)[0]);
        sampleCommit(prepared,"1,0");
        assertEquals(NOW+603,statistics(sample(1,"1",NOW+604,"#room",AD))[5]);
        assertFalse(db.portable(SCRIPT).containsKey(LuaAutoModSamples.RESULT));
        assertFalse(db.portable(SCRIPT).containsKey(LuaAutoModSamples.DONE));
        String cfg=SERVER+"\t1\t2\t1\t1\t0\t0";
        LuaScriptStorage.Snapshot reset=db.snapshot(SCRIPT,SERVER,null,NOW+605,false,null,null,null);
        assertTrue(db.commit(SCRIPT,reset.version,Arrays.asList("store",LuaAutoModConfig.WRITE,cfg),null));
        assertEquals(1,statistics(sample(1,"1",NOW+606,"#room",AD))[0]);
        sampleCommit(sample(1,"1",NOW+607,"#room",AD),"0,0");
        db.snapshot(SCRIPT,SERVER,null,NOW+607+86401,true,null,null,null);
        try(android.database.Cursor cursor=db.getReadableDatabase().rawQuery("SELECT count(*) FROM sample_owners",null)) {
            assertTrue(cursor.moveToFirst());assertEquals(0,cursor.getInt(0));
        }
    }

    @Test public void familyStatisticsIncludeAllWindowsAndConversationVeto() throws Exception {
        String young="1,111,0,0,0,1,1,0,0,0,1,1";
        String alternate="1,222,0,0,0,1,2,0,0,0,1,1";
        sampleCommit(sample(1,"1",NOW,"#room",young),"0,0");
        sampleCommit(sample(2,"1,2",NOW+100,"#else",alternate),"0,0");
        // Distinct variants, three occurrences, 100% concentration across channels.
        long[] stats=statistics(sample(1,"1,2",NOW+200,"#room",young));
        assertEquals(3,stats[14]);assertEquals(3,stats[15]);assertEquals(2,stats[17]);
        sampleCommit(sample(1,"1,2",NOW+200,"#room",young),"0,0");
        sampleCommit(sample(2,"1,2",NOW+250,"#else",TALK),"0,0");
        stats=statistics(sample(1,"1,2",NOW+300,"#room",alternate));
        assertEquals(NOW+250,stats[11]);
        // Unrelated node cannot contribute conversation or family observations.
        stats=statistics(sample(3,"3",NOW+300,"#room",alternate));
        assertEquals(0,stats[11]);assertEquals(1,stats[14]);
    }

    private LuaScriptStorage.Snapshot scopedSnapshot(long node,String ids,long at,String channel,int revision) throws IOException {
        return db.snapshot(SCRIPT,SERVER,"native|1|"+revision+"|"+INSTANCE+"|"+node+"|0|"+ids,at,false,channel,null,null);
    }
    private String stats(String command,long at) throws IOException {
        return value(db.snapshot(SCRIPT,SERVER,null,at,false,null,command,null),LuaAutoModStats.RESULT);
    }

    @Test public void statisticsKeepAllThirtyDayDetailsAndLifetimeTotalsAfterReopen() throws Exception {
        for(int i=0;i<1300;i++) {
            LuaScriptStorage.Snapshot state=scopedSnapshot(i+1,Long.toString(i+1),NOW+i,"#room",0);
            assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",LuaAutoModStats.RECORD,"1"),null));
        }
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertTrue(stats("mod stats 30d #room",NOW+1300).contains("Avvisi: 1300"));
        assertTrue(stats("mod stats 1d",NOW+1300).contains("Avvisi: 1300"));
        assertTrue(stats("mod stats all #else",NOW+1300).contains("Avvisi: 0"));
        assertTrue(stats("mod stats 30d wrong",NOW+1300).contains("Uso:"));
        db.snapshot(SCRIPT,SERVER,null,NOW+1300+LuaAutoModStats.RETENTION,true,null,null,null);
        assertTrue(stats("mod stats 30d",NOW+1300+LuaAutoModStats.RETENTION).contains("Avvisi: 0"));
        assertTrue(stats("mod stats all",NOW+1300+LuaAutoModStats.RETENTION).contains("Avvisi: 1300"));
        try(android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT count(*) FROM stats_buckets",null)) {
            assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));
        }
    }

    @Test public void statisticsCommitAtomicallyWithModerationState() throws Exception {
        LuaScriptStorage.Snapshot state=scopedSnapshot(1,"1",NOW,"#room",0);
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",LuaAutoModStats.RECORD,"2",
                    "store",shard(2),row(2,2,NOW,1)),null);
            fail("Foreign infraction accepted");
        } catch(IOException expected) { }
        assertTrue(stats("mod stats all",NOW+1).contains("Mute 2m: 0"));
        state=scopedSnapshot(1,"1",NOW+2,"#room",0);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",LuaAutoModStats.RECORD,"2",
                "store",RECORD,"2"),null));
        assertTrue(stats("mod stats all",NOW+3).contains("Mute 2m: 1"));
        assertFalse(db.portable(SCRIPT).containsKey(LuaAutoModStats.RECORD));
        assertFalse(db.portable(SCRIPT).containsKey(LuaAutoModStats.RESULT));
    }

    @Test public void legacyPartialPeriodsAndTotalsSurvivePortableStatsRoundTrip() throws Exception {
        String legacyStats=SERVER+"\t#room\t"+(NOW-100)+"\t"+(NOW-10)
                +"\t5,1,0,0,0,0,0\t"+String.format(java.util.Locale.ROOT,"%010x1%010x2",NOW-5,NOW-4);
        // A pre-v10 database may still hold shards written by an older script.
        db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null);
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.execSQL("INSERT INTO settings VALUES(?,?,?)",new Object[]{SCRIPT,"v4.stat0",legacyStats});
        raw.execSQL("DROP TABLE IF EXISTS repetition_groups");
        raw.execSQL("DROP TABLE IF EXISTS conversation_credit");
        raw.setVersion(9);
        db.close();
        db=new LuaAutoModStorage(context,directory,legacy);
        String all=stats("mod stats all",NOW+1);
        assertTrue(all.contains("Avvisi: 5"));assertTrue(all.contains("Mute 2m: 1"));
        String period=stats("mod stats 1d",NOW+1);
        assertTrue(period.contains("Avvisi: 1"));assertTrue(period.contains("periodo parziale"));
        assertFalse(db.portable(SCRIPT).containsKey("v4.stat0"));
        db.close();
        assertEquals(all,stats("mod stats all",NOW+1));
        LuaScriptStorage.Snapshot current=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null);
        try {
            db.commit(SCRIPT,current.version,Arrays.asList("store","custom","should rollback",
                    "store","v4.stat0",legacyStats),null);
            fail("Retired shard write accepted");
        } catch(IOException expected) { }
        assertFalse(db.portable(SCRIPT).containsKey("custom"));
        assertEquals(all,stats("mod stats all",NOW+1));
        java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
        db.exportStats(SCRIPT,out);
        byte[] backup=out.toByteArray();
        LuaAutoModStatsStorage.read(null,SCRIPT,new java.io.ByteArrayInputStream(backup));
        db.remove(SCRIPT);
        db.restoreStats(SCRIPT,new java.io.ByteArrayInputStream(backup));
        assertEquals(all,stats("mod stats all",NOW+1));
        assertEquals(period,stats("mod stats 1d",NOW+1));
        try {
            LuaAutoModStatsStorage.read(null,SCRIPT,new java.io.ByteArrayInputStream(
                    java.util.Arrays.copyOf(backup,backup.length-1)));
            fail("Truncated statistics backup accepted");
        } catch(IOException expected) { }
    }

    @Test public void legacyStateFileImportsStatisticsExactlyOnceAndRetainsInvalidShard() throws Exception {
        String legacyStats=SERVER+"\t#room\t"+NOW+"\t0\t1,0,0,0,0,0,0\t"
                +String.format(java.util.Locale.ROOT,"%010x1",NOW);
        legacyWrite(SCRIPT,"store","v4.stat0",legacyStats);
        legacyWrite(SCRIPT,"store","v4.stat1","malformed");
        legacyWrite(SCRIPT,"store","custom","value");
        String all=stats("mod stats all",NOW+1);
        assertTrue(all.contains("Avvisi: 1"));
        assertTrue(all.contains("periodo parziale"));
        assertEquals("value",db.portable(SCRIPT).get("custom"));
        assertFalse(db.portable(SCRIPT).containsKey("v4.stat0"));
        assertFalse(db.portable(SCRIPT).containsKey("v4.stat1"));
        assertTrue(legacy.read(SCRIPT).isEmpty());
        db.close();
        assertEquals(all,stats("mod stats all",NOW+1));
    }

    @Test public void schemaSevenRetiresWatchdogWithoutDroppingCurrentHistory() throws Exception {
        LuaScriptStorage.Snapshot state=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0",
                "store",RECORD,"2","store",LuaAutoModStats.RECORD,"2"),null));
        preference(SERVER,LuaAutoModConfig.ADD,"#room");
        preference(SERVER,LuaAutoModConfig.ALLOW,"acct\talias");
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.execSQL("CREATE TABLE watchdogs(id INTEGER PRIMARY KEY,state TEXT NOT NULL)");
        raw.execSQL("CREATE TABLE watch_refs(id INTEGER PRIMARY KEY,owner INTEGER REFERENCES watchdogs(id))");
        raw.execSQL("INSERT INTO watchdogs VALUES(1,'obsolete')");
        raw.execSQL("INSERT INTO watch_refs VALUES(1,1)");
        raw.execSQL("INSERT INTO settings VALUES(?,?,?)",new Object[]{SCRIPT,"v4.watch.meta","obsolete"});
        String old=SERVER+"\t1\tlive\t1\t1\t75\t15\t2\t3\t1\t\t30\t3\t2\t1\t123\t456";
        String other="aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        raw.execSQL("INSERT OR REPLACE INTO mod_config VALUES(?,?,?)",new Object[]{SCRIPT,SERVER,old});
        raw.execSQL("INSERT INTO mod_config VALUES(?,?,?)",new Object[]{SCRIPT,other,
                other+"\t1\tmonitor\t1\t1\t75\t15\t2\t3\t1\t\t30\t3\t2\t2\t0\t0"});
        raw.execSQL("DROP TABLE IF EXISTS repetition_groups");
        raw.execSQL("DROP TABLE IF EXISTS conversation_credit");
        raw.setVersion(7);db.close();db=new LuaAutoModStorage(context,directory,legacy);
        state=db.snapshot(SCRIPT,SERVER,wire(1,"1"),NOW+1,false,"#room","mod stato","acct");
        assertEquals(SERVER+"\t1\t1\t1\t0\t123\t456",value(state,LuaAutoModConfig.CONFIG));
        assertEquals("1",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        assertEquals(inf(2,NOW),value(state,INF));
        assertEquals(2,statistics(sample(1,"1",NOW+1,"#room",AD))[0]);
        assertTrue(stats("mod stats all",NOW+1).contains("Mute 2m: 1"));
        assertEquals(other+"\t1\t1\t0\t0\t0\t0",value(db.snapshot(SCRIPT,other,null,NOW+1,false,null,null,null),
                LuaAutoModConfig.CONFIG));
        assertFalse(db.portable(SCRIPT).containsKey("v4.watch.meta"));
        java.io.ByteArrayOutputStream exported=new java.io.ByteArrayOutputStream();
        db.exportConfig(SCRIPT,exported);
        db.remove(SCRIPT);
        db.restoreConfig(SCRIPT,new java.io.ByteArrayInputStream(exported.toByteArray()));
        state=db.snapshot(SCRIPT,SERVER,null,NOW+2,false,"#room","mod stato","acct");
        assertEquals(SERVER+"\t1\t1\t1\t0\t123\t456",value(state,LuaAutoModConfig.CONFIG));
        assertEquals("1",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        assertEquals(other+"\t1\t1\t0\t0\t0\t0",value(db.snapshot(SCRIPT,other,null,NOW+2,false,null,null,null),
                LuaAutoModConfig.CONFIG));
        // A portable backup from v7 also cannot promote MONITOR into LIVE.
        java.io.ByteArrayOutputStream oldBackup=new java.io.ByteArrayOutputStream();
        try(java.io.DataOutputStream data=new java.io.DataOutputStream(oldBackup)) {
            data.writeInt(0x41434631);data.writeByte(1);data.writeUTF(other);
            data.writeUTF(other+"\t1\tmonitor\t1\t1\t75\t15\t2\t3\t5\t\t30\t3\t2\t2\t0\t0");
            data.writeByte(0);
        }
        db.restoreConfig(SCRIPT,new java.io.ByteArrayInputStream(oldBackup.toByteArray()));
        assertEquals(other+"\t1\t5\t0\t0\t0\t0",value(db.snapshot(SCRIPT,other,null,NOW+3,false,null,null,null),
                LuaAutoModConfig.CONFIG));
        try(android.database.Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT name FROM sqlite_master WHERE name IN ('watchdogs','watch_refs')",null)) {
            assertFalse(c.moveToFirst());
        }
        try(android.database.Cursor c=db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)) {
            assertFalse(c.moveToFirst());
        }
    }

    @Test public void retiredProtocolAndForeignSampleChannelAreRejected() throws Exception {
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,wire(1,"1"),NOW,false,"#room",null,null);
        try {
            db.prepareSamples(SCRIPT,state.version,"#other",AD);
            fail("Foreign sample channel");
        } catch(IOException expected) { }
        try {
            db.prepareSamples(SCRIPT,state.version,"#room","W1\nn,900,75,\n");
            fail("Retired combined protocol");
        } catch(IOException expected) { }
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store","v4.watch.meta","1,0,0,0"),null);
            fail("Retired watchdog write");
        } catch(IOException expected) { }
    }

    @Test public void compactionPreservesInfractionAndReceipt() throws Exception {
        String source="session:1";
        LuaScriptStorage.Snapshot state=snap(1,"1",NOW);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"3"),source));
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.disableWriteAheadLogging();
        raw.execSQL("PRAGMA auto_vacuum=0");
        raw.execSQL("VACUUM");
        raw.execSQL("INSERT INTO settings(script,k,v) VALUES('discard','payload',zeroblob(14*1024*1024))");
        raw.execSQL("DELETE FROM settings WHERE script='discard'");
        assertTrue(db.compactFreedPages());
        assertFalse(db.compactFreedPages());
        assertTrue(db.inboxAcked(SCRIPT,source));
        assertEquals(inf(3,NOW),value(snap(1,"1",NOW+1),INF));
    }

    @Test public void strongestHistoryBeyondFirstSqlBatchRemainsReachable() throws Exception {
        save(1,1,NOW,1);
        save(270,4,NOW+1,1);
        save(269,3,NOW+2,1);
        String ids=java.util.stream.LongStream.rangeClosed(1,270)
                .mapToObj(Long::toString).collect(java.util.stream.Collectors.joining(","));
        LuaScriptStorage.Snapshot selected=snap(1,ids,NOW+3);
        assertEquals(inf(4,NOW+1),value(selected,INF));
        // A later actual-sender sanction must not overwrite the source alias.
        assertTrue(db.commit(SCRIPT,selected.version,Arrays.asList("store",RECORD,"5"),null));
        assertEquals(inf(4,NOW+1),value(snap(270,"270",NOW+4),INF));
        assertEquals(inf(5,NOW+3),value(snap(1,"1",NOW+4),INF));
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
            String seed="native|1|0|"+instance+"|"+last+"|0|"+last;
            LuaScriptStorage.Snapshot initial=db.snapshot(SCRIPT,SERVER,seed,seconds,false,null,null,null);
            assertTrue(db.commit(SCRIPT,initial.version,Arrays.asList("store",RECORD,"4"),null));
            String[] capture=LuaArchiveIdentity.capture(context,new String[]{"guest","host0","","largeAccount",""},
                    io.mrarm.irc.identity.IdentityRecognition.SIMOSNAP,io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459);
            LuaArchiveIdentity bridge=new LuaArchiveIdentity();
            String wire=bridge.resolveQueued(context,bridge.anchor(context,capture,"Large0",seconds*1000,seconds));
            assertEquals("4",wire.split("\\|",-1)[5]);
            LuaScriptStorage.Snapshot projected=db.snapshot(SCRIPT,SERVER,wire,seconds+1,false,null,null,null);
            assertEquals(inf(4,seconds),value(projected,INF));
            LuaScriptStorage.Snapshot lastState=db.snapshot(SCRIPT,SERVER,seed,seconds+1,false,"#room",null,null);
            LuaScriptStorage.Snapshot lastSample=db.prepareSamples(SCRIPT,lastState.version,"#room",AD);
            sampleCommit(lastSample,"0,0");
            LuaScriptStorage.Snapshot component=db.snapshot(SCRIPT,SERVER,wire,seconds+2,false,"#room",null,null);
            assertEquals(2,statistics(db.prepareSamples(SCRIPT,component.version,"#room",AD))[0]);
            io.mrarm.irc.identity.IdentityArchive.Evidence edge=archive.related(first,now,64).evidence.get(0);
            archive.suppressKey(first,edge.kind,edge.key,true);
            String separated=bridge.resolveQueued(context,bridge.anchor(context,capture,"Large0",seconds*1000,seconds));
            assertEquals("0,0",value(db.snapshot(SCRIPT,SERVER,separated,seconds+2,false,null,null,null),INF));
            LuaScriptStorage.Snapshot split=db.snapshot(SCRIPT,SERVER,separated,seconds+3,false,"#room",null,null);
            assertEquals(1,statistics(db.prepareSamples(SCRIPT,split.version,"#room",AD))[0]);
            assertEquals(inf(4,seconds),value(db.snapshot(SCRIPT,SERVER,seed,seconds+2,false,null,null,null),INF));
        } finally { archive.clear(); }
    }

    @Test public void migratesNativeRowsAndKeepsSettingsWithoutPortableNodeReferences() throws Exception {
        legacyWrite(SCRIPT,"store",shard(1),row(1,2,NOW,1));
        legacyWrite(SCRIPT,"store","v4.allow",SERVER+"|legacyaccount\toldnick");
        legacyWrite(SCRIPT,"store","v4.g0","obsolete links");
        String old=SERVER+"/a:old-account";
        int h=0;for(char c:old.toCharArray())h=(h*33+c)%20;
        String oldShard=String.format(java.util.Locale.ROOT,"v4.s%02d",h);
        Map<String,String> prior=legacy.read(SCRIPT);
        legacyWrite(SCRIPT,"store",oldShard,prior.getOrDefault(oldShard,"")
                +(prior.containsKey(oldShard)?"\n":"")+old+"\t5\t"+NOW+"\t1");
        assertEquals(inf(2,NOW),value(snap(1,"1",NOW+1),INF));
        assertTrue(legacy.read(SCRIPT).isEmpty());
        Map<String,String> portable=db.portable(SCRIPT);
        assertFalse(portable.containsKey("v4.allow"));
        assertEquals("1",value(db.snapshot(SCRIPT,SERVER,null,NOW+1,false,"#room",null,"legacyaccount"),
                LuaAutoModConfig.EXEMPT));
        assertFalse(portable.containsKey(shard(1)));
        assertFalse(portable.containsKey("v4.g0"));
        assertFalse(portable.containsKey(INF));
        assertFalse(portable.containsKey(RECORD));
        assertEquals("0,0",value(snap(2,"2",NOW+1),INF));
        db.close();
        db=new LuaAutoModStorage(context,directory,legacy);
        assertEquals(inf(2,NOW),value(snap(1,"1",NOW+2),INF));
    }

    private void preference(String server,String key,String value) throws Exception {
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,server,null,NOW,false,null,null,null);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",key,value),null));
    }

    @Test public void nativePreferencesGrowPastLegacyBlobAndStayBoundedAtDelivery() throws Exception {
        String other="aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        String suffix="abcdefghijklmnopqrstuvwxyz0123456789";
        long bytes=0;
        for(int i=0;i<240;i++) {
            String channel="#room"+i+suffix,account="account"+i+suffix;
            bytes+=channel.length()+account.length()+SERVER.length()+suffix.length();
            preference(SERVER,LuaAutoModConfig.ADD,channel);
            preference(SERVER,LuaAutoModConfig.ALLOW,account+"\t"+suffix+i);
        }
        assertTrue(bytes>8192);
        preference(other,LuaAutoModConfig.ADD,"#isolated");
        preference(other,LuaAutoModConfig.ALLOW,"second\tothernick");
        String channel="#room239"+suffix,account="account239"+suffix;
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,null,NOW,false,channel,"mod stato",account);
        assertEquals("240",value(state,LuaAutoModConfig.COUNT));
        assertEquals("1",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        assertNull(value(state,"v4.cfg"));assertNull(value(state,"v4.allow"));
        assertTrue(state.pairs().toString().length()<2000);
        state=db.snapshot(SCRIPT,other,null,NOW,false,channel,"mod stato",account);
        assertEquals("0",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("0",value(state,LuaAutoModConfig.EXEMPT));
        assertEquals("1",value(state,LuaAutoModConfig.COUNT));
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,"mod canali list 2",null);
        assertTrue(value(state,LuaAutoModConfig.LIST).contains("Pagina 2"));
        assertTrue(LuaAutoModConfig.bytes(value(state,LuaAutoModConfig.LIST))<512);
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,"mod whitelist list 2",null);
        assertTrue(value(state,LuaAutoModConfig.LIST).contains("Pagina 2"));
        assertTrue(LuaAutoModConfig.bytes(value(state,LuaAutoModConfig.LIST))<512);
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,channel,null,account);
        assertEquals("1",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
        db.exportConfig(SCRIPT,out);
        byte[] backup=out.toByteArray();assertTrue(backup.length>8192);
        LuaAutoModConfigStorage.read(null,SCRIPT,new java.io.ByteArrayInputStream(backup));
        db.remove(SCRIPT);
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,channel,"mod stato",account);
        assertEquals("0",value(state,LuaAutoModConfig.COUNT));
        assertEquals("0",value(state,LuaAutoModConfig.EXEMPT));
        db.restoreConfig(SCRIPT,new java.io.ByteArrayInputStream(backup));
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,channel,"mod stato",account);
        assertEquals("240",value(state,LuaAutoModConfig.COUNT));
        assertEquals("1",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        try {
            db.restoreConfig(SCRIPT,new java.io.ByteArrayInputStream(Arrays.copyOf(backup,backup.length-1)));
            fail("Truncated configuration backup accepted");
        }catch(IOException expected) { }
        assertEquals("1",value(db.snapshot(SCRIPT,SERVER,null,NOW,false,channel,null,account),LuaAutoModConfig.EXEMPT));
        preference(SERVER,LuaAutoModConfig.DROP,channel);
        preference(SERVER,LuaAutoModConfig.DISALLOW,suffix+239);
        state=db.snapshot(SCRIPT,SERVER,null,NOW,false,channel,"mod stato",account);
        assertEquals("239",value(state,LuaAutoModConfig.COUNT));
        assertEquals("0",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("0",value(state,LuaAutoModConfig.EXEMPT));
    }

    @Test public void schemaSixPreferencesMigratePreservingScopeEpochAndDefaults() throws Exception {
        db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null);
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        for(String table:LuaAutoModConfigStorage.TABLES)raw.execSQL("DROP TABLE "+table);
        String other="aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        raw.execSQL("INSERT INTO settings VALUES(?,?,?)",new Object[]{SCRIPT,"v4.cfg",
                SERVER+"\t0\tlive\t1\t0\t85\t30\t3\t4\t8\t#room,#more\t15\t4\t2\t0\t123\t456"+
                "\n"+other+"\t1\tmonitor\t1\t1\t75\t15\t2\t3\t1\t#second"});
        raw.execSQL("INSERT INTO settings VALUES(?,?,?)",new Object[]{SCRIPT,"v4.allow",
                SERVER+"|account\toldnick\n"+other+"|otheracct\tothernick"});
        raw.execSQL("DROP TABLE IF EXISTS repetition_groups");
        raw.execSQL("DROP TABLE IF EXISTS conversation_credit");
        raw.setVersion(6);db.close();db=new LuaAutoModStorage(context,directory,legacy);
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,null,NOW,false,"#more","mod stato","account");
        assertEquals("2",value(state,LuaAutoModConfig.COUNT));
        assertEquals("1",value(state,LuaAutoModConfig.CHANNEL));
        assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        LuaAutoModConfig.Config cfg=LuaAutoModConfig.parse(value(state,LuaAutoModConfig.CONFIG),false);
        assertEquals(8,cfg.epoch);
        assertEquals(SERVER+"\t0\t8\t1\t0\t123\t456",cfg.wire);
        state=db.snapshot(SCRIPT,other,null,NOW,false,"#second","mod stato","otheracct");
        assertEquals("1",value(state,LuaAutoModConfig.COUNT));assertEquals("1",value(state,LuaAutoModConfig.EXEMPT));
        assertEquals(other+"\t1\t1\t0\t0\t0\t0",value(state,LuaAutoModConfig.CONFIG));
        assertFalse(db.portable(SCRIPT).containsKey("v4.cfg"));assertFalse(db.portable(SCRIPT).containsKey("v4.allow"));
    }

    @Test public void directProtocolRejectsMissingScopeDuplicateAndForgedPayloads() throws Exception {
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null);
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"1"),null);
            fail("Unverified write accepted");
        } catch(IOException expected) { }
        state=snap(1,"1",NOW);
        assertEquals("0,0",value(state,INF));
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"1","store",RECORD,"2"),null);
            fail("Duplicate decision accepted");
        } catch(IOException expected) { }
        assertEquals("0,0",value(snap(1,"1",NOW),INF));
        state=snap(1,"1",NOW);
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,row(2,5,NOW,1)),null);
            fail("Forged scope accepted");
        } catch(IOException expected) { }
        state=snap(1,"1",NOW);
        try {
            db.commit(SCRIPT,state.version,Arrays.asList("store",INF,"5,"+NOW),null);
            fail("Read-only projection write accepted");
        } catch(IOException expected) { }
        assertEquals("0,0",value(snap(1,"1",NOW),INF));
        assertEquals("0,0",value(snap(2,"2",NOW),INF));
    }

    @Test public void rejectsForeignWritesAtomicallyAndHonorsEpochAndExpiry() throws Exception {
        save(1,2,NOW,1);
        LuaScriptStorage.Snapshot s=snap(1,"1",NOW+1);
        try {
            db.commit(SCRIPT,s.version,Arrays.asList("store","v4.allow","changed",
                    "store",shard(2),row(2,5,NOW+1,1)),null);
            fail("foreign native node accepted");
        } catch(IOException expected) { }
        assertFalse(db.portable(SCRIPT).containsKey("v4.allow"));
        assertEquals("0,0",value(snap(2,"2",NOW+2),INF));
        String cfg=SERVER+"\t1\t2\t1\t1\t0\t0";
        s=db.snapshot(SCRIPT,SERVER,null,NOW+3,false,null,null,null);
        assertTrue(db.commit(SCRIPT,s.version,Arrays.asList("store",LuaAutoModConfig.WRITE,cfg),null));
        assertEquals("0,0",value(snap(1,"1",NOW+4),INF));
        save(1,1,NOW+5,2);
        db.snapshot(SCRIPT,SERVER,null,NOW+86405,true,null,null,null);
        assertEquals("0,0",value(snap(1,"1",NOW+86405),INF));
        db.remove(SCRIPT);
        assertTrue(db.portable(SCRIPT).isEmpty());
    }

    @Test public void schemaEightRetiresPreviousSessionReceiptsButPreservesState() throws Exception {
        LuaScriptStorage.Snapshot state=snap(1,"1",NOW);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"3"),null));
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.execSQL("DROP TABLE inbox_acks");
        raw.execSQL("CREATE TABLE inbox_acks(script TEXT NOT NULL,source TEXT NOT NULL,PRIMARY KEY(script,source)) WITHOUT ROWID");
        raw.execSQL("INSERT INTO inbox_acks VALUES(?,?)",new Object[]{SCRIPT,"previous:1"});
        raw.execSQL("INSERT INTO inbox_acks VALUES(?,?)",new Object[]{SCRIPT,"previous:2"});
        raw.execSQL("DROP TABLE IF EXISTS repetition_groups");
        raw.execSQL("DROP TABLE IF EXISTS conversation_credit");
        raw.setVersion(8);
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertFalse(db.inboxAcked(SCRIPT,"previous:1"));
        assertFalse(db.inboxAcked(SCRIPT,"previous:2"));
        assertEquals(inf(3,NOW),value(snap(1,"1",NOW+1),INF));
        state=snap(1,"1",NOW+1);
        assertFalse(db.commit(SCRIPT,state.version,java.util.Collections.emptyList(),"new:1"));
        state=snap(1,"1",NOW+2);
        assertFalse(db.commit(SCRIPT,state.version,java.util.Collections.emptyList(),"new:2"));
        try(android.database.Cursor cursor=db.getReadableDatabase().rawQuery(
                "SELECT count(*) FROM inbox_acks WHERE script=?",new String[]{SCRIPT})) {
            assertTrue(cursor.moveToFirst());
            assertEquals(2,cursor.getInt(0));
        }
        assertTrue(db.inboxAcked(SCRIPT,"new:1"));
        assertTrue(db.inboxAcked(SCRIPT,"new:2"));
    }

    @Test public void multipleReceiptsSurviveFlushAndRejectEarlierReplay() throws Exception {
        LuaScriptStorage.Snapshot first=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,first.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"batch:1"));
        LuaScriptStorage.Snapshot second=sample(1,"1",NOW+1,"#room",AD);
        assertTrue(db.commit(SCRIPT,second.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"batch:2"));
        assertTrue(db.inboxAcked(SCRIPT,"batch:1"));
        assertTrue(db.inboxAcked(SCRIPT,"batch:2"));
        db.flushBufferedSamples();
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertTrue(db.inboxAcked(SCRIPT,"batch:1"));
        assertTrue(db.inboxAcked(SCRIPT,"batch:2"));
        LuaScriptStorage.Snapshot third=snap(1,"1",NOW+2);
        try {
            db.commit(SCRIPT,third.version,Arrays.asList("store",RECORD,"2"),"batch:1");
            fail("Earlier receipt must prevent duplicate decision");
        } catch(IOException expected) { }
    }

    @Test public void retiredBufferedReceiptDoesNotDiscardItsSample() throws Exception {
        LuaScriptStorage.Snapshot first=sample(1,"1",NOW,"#room",AD);
        assertTrue(db.commit(SCRIPT,first.version,Arrays.asList("store",LuaAutoModSamples.DONE,"0,0"),"batch:1"));
        db.retireInboxReceipt(SCRIPT,"batch:1");
        db.flushBufferedSamples();
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertFalse(db.inboxAcked(SCRIPT,"batch:1"));
        assertEquals(2,statistics(sample(1,"1",NOW+301,"#room",AD))[0]);
    }

    @Test public void retirementIsPerSourceAndRetriesAfterRollback() throws Exception {
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT);
        state=db.applyBatch(SCRIPT,state.version,java.util.Collections.emptyList(),"batch:1");
        db.applyBatch(SCRIPT,state.version,java.util.Collections.emptyList(),"batch:2");
        db.retireInboxReceipt(SCRIPT,"batch:1");
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.execSQL("CREATE TRIGGER fail_retire BEFORE DELETE ON inbox_acks BEGIN SELECT RAISE(ABORT,'test failure'); END");
        try {db.flushBufferedSamples();fail("Expected rollback");} catch(IOException expected) {}
        assertTrue(db.inboxAcked(SCRIPT,"batch:1"));
        assertTrue(db.inboxAcked(SCRIPT,"batch:2"));
        raw.execSQL("DROP TRIGGER fail_retire");
        db.flushBufferedSamples();
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertFalse(db.inboxAcked(SCRIPT,"batch:1"));
        assertTrue(db.inboxAcked(SCRIPT,"batch:2"));
    }

    @Test public void schemaElevenMigratesExistingReceiptWithoutLosingState() throws Exception {
        LuaScriptStorage.Snapshot state=snap(1,"1",NOW);
        db.commit(SCRIPT,state.version,Arrays.asList("store",RECORD,"3"),"previous:1");
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        raw.execSQL("ALTER TABLE inbox_acks RENAME TO new_acks");
        raw.execSQL("CREATE TABLE inbox_acks(script TEXT PRIMARY KEY,source TEXT NOT NULL) WITHOUT ROWID");
        raw.execSQL("INSERT INTO inbox_acks SELECT script,source FROM new_acks");
        raw.execSQL("DROP TABLE new_acks");
        raw.execSQL("DROP TABLE IF EXISTS repetition_groups");
        raw.execSQL("DROP TABLE IF EXISTS conversation_credit");
        raw.setVersion(11);
        db.close();db=new LuaAutoModStorage(context,directory,legacy);
        assertTrue(db.inboxAcked(SCRIPT,"previous:1"));
        assertEquals(inf(3,NOW),value(snap(1,"1",NOW+1),INF));
        state=snap(1,"1",NOW+2);
        db.commit(SCRIPT,state.version,java.util.Collections.emptyList(),"previous:2");
        assertTrue(db.inboxAcked(SCRIPT,"previous:1"));
        assertTrue(db.inboxAcked(SCRIPT,"previous:2"));
    }

    @Test public void sqlPruningAccumulatesLifetimeBucketsOnlyOnceAcrossRuns() throws Exception {
        android.database.sqlite.SQLiteDatabase raw=db.getWritableDatabase();
        long t=NOW-LuaAutoModStats.RETENTION;
        for(int i=0;i<5;i++)LuaAutoModStatsStorage.record(raw,SCRIPT,SERVER,"#room",t+i,1);
        LuaAutoModStatsStorage.record(raw,SCRIPT,SERVER,"#else",t+4,2);
        raw.beginTransaction();
        try {
            LuaAutoModStatsStorage.prune(raw,NOW+2);
            LuaAutoModStatsStorage.prune(raw,NOW+2);
            LuaAutoModStatsStorage.prune(raw,NOW+5);
            raw.setTransactionSuccessful();
        } finally {raw.endTransaction();}
        try(android.database.Cursor c=raw.rawQuery("SELECT channel,at,kind,n FROM stats_buckets ORDER BY channel",null)) {
            assertTrue(c.moveToNext());assertEquals("#else",c.getString(0));assertEquals(0,c.getLong(1));
            assertEquals(2,c.getInt(2));assertEquals(1,c.getLong(3));
            assertTrue(c.moveToNext());assertEquals("#room",c.getString(0));assertEquals(0,c.getLong(1));
            assertEquals(1,c.getInt(2));assertEquals(5,c.getLong(3));assertFalse(c.moveToNext());
        }
        try(android.database.Cursor c=raw.rawQuery("SELECT cut FROM stats_coverage WHERE channel='#room'",null)) {
            assertTrue(c.moveToFirst());assertEquals(t+4,c.getLong(0));
        }
    }

    @Test public void genericMutationQuotaIsAtomicAndNoopRemainsNoop() throws Exception {
        LuaScriptStorage.Snapshot state=db.snapshot(SCRIPT,SERVER,null,NOW,false,null,null,null);
        assertTrue(db.commit(SCRIPT,state.version,Arrays.asList("store","custom","é","store","other","x"),null));
        state=db.snapshot(SCRIPT,SERVER,null,NOW+1,false,null,null,null);
        assertFalse(db.commit(SCRIPT,state.version,Arrays.asList("store","custom","é"),null));
        state=db.snapshot(SCRIPT,SERVER,null,NOW+2,false,null,null,null);
        List<String> actions=new ArrayList<>();
        for(int i=0;i<LuaStorageQuota.MAX_KEYS-1;i++)
            java.util.Collections.addAll(actions,"store","key"+i,"x");
        java.util.Collections.addAll(actions,"erase","custom","1");
        assertEquals(LuaDiagnosticService.MAX_ACTIONS*3,actions.size());
        try {db.commit(SCRIPT,state.version,actions,null);fail("Intermediate quota accepted");}
        catch(IOException expected) {assertEquals("Too many Lua storage keys",expected.getMessage());}
        Map<String,String> retained=db.portable(SCRIPT);
        assertEquals(2,retained.size());
        assertEquals("é",retained.get("custom"));
        assertEquals("x",retained.get("other"));
    }
}
