package io.mrarm.irc.lua;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LuaAutoModInboxTest {
    private static final String[] SENDER={"ident","host","+","account","","network","RFC1459","1","scope"};
    private final Context context=ApplicationProvider.getApplicationContext();
    private File file(){return new File(context.getCacheDir(),"inbox-"+UUID.randomUUID()+".sqlite");}
    private static LuaScriptStore.Script script(String id,String hash,String name,boolean storage){
        return new LuaScriptStore.Script(id,name,hash,Arrays.asList("net1","net2","net"),true,
                false,true,false,storage,"");
    }
    private static long add(LuaAutoModInbox inbox,String session,String script,String hash,String server,
                            String text,String source,long at,long generation,int policy,String[] sender,
                            String anchor,long membership,long nanos){
        return inbox.add(session,script,hash,server,"#room","Nick",text,source,at,generation,policy,
                new LuaAutoModInbox.Payload("message","normal",source,"","",sender,3),anchor,membership,nanos);
    }
    private static void deleteDatabase(File file){
        SQLiteDatabase.deleteDatabase(file);
        SQLiteDatabase.deleteDatabase(new File(file.getPath()+".recovery"));
    }

    @Test public void diskFifoRetainsFiveThousandEventsWithOneActiveTicketPerScript() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaScriptStore.Script normal=script("script","hash","reader.lua",true);
        LuaScriptStore.Script mod=script("other","hash","automod_v4.lua",true);
        try{
            assertEquals(0,inbox.beginSession("session",Arrays.asList(normal,mod)));
            long[] ids=new long[5000];
            for(int i=0;i<ids.length;i++)
                ids[i]=add(inbox,"","script","hash",i%2==0?"net1":"net2","message "+i,"session:"+i,
                        1000+i,1,2,SENDER,"anchor-"+i,5,123+i);
            add(inbox,"session","other","hash","net1","other","session:0",1000,1,2,SENDER,"",0,0);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(0,inbox.beginSession("session",Arrays.asList(normal,mod)));
            assertEquals(5001,inbox.count());
            assertTrue(inbox.hasPending("script"));assertTrue(inbox.hasPending("other"));
            assertFalse(inbox.hasPending("absent"));
            LuaDispatchSlots slots=new LuaDispatchSlots();
            LuaDispatchSlots.Ticket other=slots.reserve("other",inbox.first("other").id,"session:0");
            for(int i=0;i<ids.length;i++){
                LuaAutoModInbox.Row row=inbox.first("script");
                assertNotNull(row);assertEquals(ids[i],row.id);
                LuaAutoModInbox.Payload p=row.payload();
                assertEquals("message "+i,p.text);assertArrayEquals(SENDER,p.sender);
                assertEquals(i%2==0?"net1":"net2",row.server);
                assertEquals("session:"+i,row.source);assertEquals(1000+i,row.at);
                assertEquals(1,row.generation);assertEquals(2,row.policy);
                assertEquals("anchor-"+i,row.anchor);assertEquals(5,row.membership);
                assertEquals(123+i,row.receivedNanos);
                LuaDispatchSlots.Ticket ticket=slots.reserve("script",row.id,row.source);
                assertNotNull(ticket);assertNull(slots.reserve("script",row.id,row.source));
                assertEquals(2,slots.size());
                assertTrue(inbox.remove(row.id));assertFalse(inbox.remove(row.id));
                slots.finish(ticket);assertFalse(slots.valid(ticket));
            }
            assertNull(inbox.first("script"));assertEquals(1,inbox.count());
            assertFalse(inbox.hasPending("script"));assertTrue(inbox.hasPending("other"));
            assertEquals(2,slots.peak());assertTrue(slots.valid(other));
            assertEquals(1,inbox.beginSession("new-process",Arrays.asList(normal,mod)));
            assertEquals(0,inbox.count());
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void failedSqlDeletionKeepsQueueAndCanBeRetried() {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaInboxDeletions pending=new LuaInboxDeletions();
        try {
            long id=add(inbox,"","mod","hash","net","first","session:1",1,1,1,SENDER,"",0,0);
            pending.add(id,"mod","session:1",true);
            SQLiteDatabase sql=inbox.getWritableDatabase();
            sql.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON inbox BEGIN SELECT RAISE(ABORT,'test failure'); END");
            try {
                inbox.removeIds(Collections.singletonList(id));
                fail("Expected SQLite deletion failure");
            } catch(android.database.sqlite.SQLiteException expected) { }
            assertEquals(1,inbox.count());
            assertTrue(pending.hasScript("mod"));
            sql.execSQL("DROP TRIGGER reject_delete");
            assertEquals(1,inbox.removeIds(Collections.singletonList(id)));
            LuaInboxDeletions.Entry entry=pending.snapshot(true).get(0);
            pending.finish(entry,()->true);
            assertEquals(0,inbox.count());
            assertFalse(pending.hasScript("mod"));
            assertEquals(0,inbox.removeIds(Collections.singletonList(id)));
        } finally {inbox.close();deleteDatabase(file);}
    }


    @Test public void partialDeleteAcrossSpoolsCanRetryWithoutSkippingRemainingRows() {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        SQLiteDatabase recovery=null;
        try {
            long first=add(inbox,"","mod","hash","net","first","s:1",1,1,1,SENDER,"",0,0);
            inbox.getWritableDatabase().execSQL("CREATE TRIGGER reject_insert BEFORE INSERT ON inbox BEGIN SELECT RAISE(ABORT,'spill'); END");
            long second=add(inbox,"","mod","hash","net","second","s:2",2,1,1,SENDER,"",0,0);
            assertTrue(inbox.recovering());
            File secondary=new File(file.getPath()+".recovery");
            recovery=SQLiteDatabase.openDatabase(secondary.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
            recovery.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON inbox BEGIN SELECT RAISE(ABORT,'delete'); END");
            try {
                inbox.removeIds(Arrays.asList(first,second));
                fail("Expected recovery deletion failure");
            } catch(android.database.sqlite.SQLiteException expected) { }
            assertEquals(second,inbox.first("mod").id);
            recovery.execSQL("DROP TRIGGER reject_delete");
            assertEquals(1,inbox.removeIds(Arrays.asList(first,second)));
            assertNull(inbox.first("mod"));
            assertEquals(0,inbox.removeIds(Arrays.asList(first,second)));
        } finally {
            if(recovery!=null)recovery.close();
            inbox.close();deleteDatabase(file);
        }
    }


    @Test public void eightLogicalEventsRetainOrderAcrossDeleteFailureAndRetry() {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaInboxDeletions pending=new LuaInboxDeletions();
        try {
            java.util.List<Long> ids=new java.util.ArrayList<>();
            for(int i=1;i<=9;i++)
                ids.add(add(inbox,"","mod","hash","net","msg","s:"+i,i,1,1,SENDER,"",0,0));
            long other=add(inbox,"","other","hash","net","other","o:1",10,1,1,SENDER,"",0,0);
            LuaDispatchSlots.Ticket ticket=slots.reserve("mod",ids.get(0),"s:1");
            for(int i=0;i<8;i++) {
                assertNotNull(ticket);
                assertEquals(ids.get(i).longValue(),ticket.inboxId);
                ticket.committed=true;
                pending.add(ticket.inboxId,ticket.script,ticket.inboxSource,true);
                if(i<7) {
                    LuaAutoModInbox.Row next=inbox.firstAfter("mod",ticket.inboxId);
                    assertEquals(ids.get(i+1).longValue(),next.id);
                    ticket=slots.advanceLogical(ticket,next.id,next.source,true);
                }
            }
            assertEquals(8,pending.snapshot(true).size());
            SQLiteDatabase sql=inbox.getWritableDatabase();
            sql.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON inbox BEGIN SELECT RAISE(ABORT,'test failure'); END");
            try {
                inbox.removeIds(ids.subList(0,8));
                fail("Expected failure");
            } catch(android.database.sqlite.SQLiteException expected) { }
            assertEquals(ids.get(0).longValue(),inbox.first("mod").id);
            assertEquals(8,pending.snapshot(true).size());
            assertEquals(other,inbox.first("other").id);
            sql.execSQL("DROP TRIGGER reject_delete");
            assertEquals(8,inbox.removeIds(ids.subList(0,8)));
            for(LuaInboxDeletions.Entry entry:pending.snapshot(true))
                pending.finish(entry,()->true);
            assertFalse(pending.hasScript("mod"));
            assertEquals(ids.get(8).longValue(),inbox.first("mod").id);
            assertEquals(other,inbox.first("other").id);
            slots.finish(ticket);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void logicalNextCrossesCachedPrefixWithoutSkippingRows() {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            long[] ids=new long[10];
            for(int i=0;i<ids.length;i++)
                ids[i]=add(inbox,"","mod","hash","net","message","s:"+i,i,1,1,SENDER,"",0,0);
            assertEquals(ids[0],inbox.first("mod").id);
            for(int i=0;i<ids.length-1;i++)
                assertEquals(ids[i+1],inbox.firstAfter("mod",ids[i]).id);
            assertNull(inbox.firstAfter("mod",ids[ids.length-1]));
            assertEquals(ids[0],inbox.first("mod").id);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void logicalNextKeepsPhysicalHeadAndPreservesRecoveryOrder() {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            long first=add(inbox,"","mod","hash","net","first","s:1",1,1,1,SENDER,"",0,0);
            long journal=add(inbox,"","mod","hash","net","journal","s:j",2,1,1,SENDER,"",0,0);
            long second=add(inbox,"","mod","hash","net","second","s:2",3,1,1,SENDER,"",0,0);
            inbox.plan(journal,"J:[0,\"{}\"]");
            assertEquals(first,inbox.first("mod").id);
            assertEquals(second,inbox.firstAfter("mod",first).id);
            assertEquals(first,inbox.first("mod").id);
            inbox.getWritableDatabase().execSQL("CREATE TRIGGER reject_insert BEFORE INSERT ON inbox BEGIN SELECT RAISE(ABORT,'test failure'); END");
            long third=add(inbox,"","mod","hash","net","third","s:3",4,1,1,SENDER,"",0,0);
            assertTrue(inbox.recovering());
            assertEquals(second,inbox.firstAfter("mod",first).id);
            assertEquals(third,inbox.firstAfter("mod",second).id);
            assertNull(inbox.firstAfter("mod",third));
            assertEquals(first,inbox.first("mod").id);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void multipleHeadsPreservePrimaryAndRecoveryOrderAndSkipJournal(){
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            long a=add(inbox,"","a","hash","net","first","a:1",1,1,1,SENDER,"",0,0);
            long b=add(inbox,"","b","hash","net","second","b:1",2,1,1,SENDER,"",0,0);
            long next=add(inbox,"","a","hash","net","next","a:2",3,1,1,SENDER,"",0,0);
            assertEquals(a,inbox.firsts(Arrays.asList("a","b","absent")).get("a").id);
            assertEquals(b,inbox.firsts(Arrays.asList("a","b")).get("b").id);
            inbox.plan(a,"J:[0,\"{}\"]");
            assertEquals(next,inbox.firsts(Arrays.asList("a","b")).get("a").id);
            inbox.getWritableDatabase().execSQL("CREATE TRIGGER reject_batch BEFORE INSERT ON inbox WHEN NEW.source='c:1' BEGIN SELECT RAISE(ABORT,'temporary failure'); END");
            long c=add(inbox,"","c","hash","net","recovery","c:1",4,1,1,SENDER,"",0,0);
            assertTrue(inbox.recovering());
            java.util.Map<String,LuaAutoModInbox.Row> heads=inbox.firsts(Arrays.asList("a","b","c","absent"));
            assertEquals(3,heads.size());assertEquals(next,heads.get("a").id);
            assertEquals(b,heads.get("b").id);assertEquals(c,heads.get("c").id);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void emptyHeadCacheIsInvalidatedByAdmissionAndJournalPlan(){
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            assertNull(inbox.first("reader"));
            long reads=inbox.headCounters()[0];
            assertFalse(inbox.hasPending("reader"));
            assertTrue(inbox.firsts(Collections.singletonList("reader")).isEmpty());
            assertEquals(reads,inbox.headCounters()[0]);
            long id=add(inbox,"","reader","hash","net","text","s:1",1,1,1,SENDER,"",0,0);
            assertEquals(id,inbox.first("reader").id);
            inbox.plan(id,"J:[0,\"{}\"]");
            assertNull(inbox.first("reader"));
            inbox.plan(id,"");
            assertEquals(id,inbox.first("reader").id);
            assertTrue(inbox.remove(id));assertNull(inbox.first("reader"));
            long next=add(inbox,"","reader","hash","net","next","s:2",2,1,1,SENDER,"",0,0);
            assertEquals(next,inbox.first("reader").id);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void committedRowsReuseKnownCompleteFifoAndOverflowFallsBack(){
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            assertNull(inbox.first("reader"));
            long queries=inbox.headCounters()[0];
            long a=add(inbox,"","reader","hash","net","first","s:1",1,1,1,SENDER,"",0,0);
            long b=add(inbox,"","reader","hash","net","second","s:2",2,1,1,SENDER,"",0,0);
            assertEquals(a,inbox.first("reader").id);
            assertTrue(inbox.remove(a));assertEquals(b,inbox.first("reader").id);
            assertTrue(inbox.remove(b));assertNull(inbox.first("reader"));
            assertEquals(queries,inbox.headCounters()[0]);
            assertEquals(2,inbox.headCounters()[2]);
            long first=0;
            for(int i=3;i<13;i++){
                long id=add(inbox,"","reader","hash","net","overflow","s:"+i,i,1,1,SENDER,"",0,0);
                if(i==3)first=id;
            }
            assertEquals(first,inbox.first("reader").id);
            assertTrue(inbox.headCounters()[0]>queries);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(first,inbox.first("reader").id);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void largeFifoUsesBoundedPrefixesWithoutLosingLaterAdmissions() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            long[] ids=new long[20];
            for(int i=0;i<ids.length;i++)
                ids[i]=add(inbox,"","reader","hash",i%2==0?"net1":"net2","m"+i,"s:"+i,
                        i,1,1,SENDER,"",0,0);
            long other=add(inbox,"","other","hash","net1","other","other:1",21,1,1,SENDER,"",0,0);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            java.util.Map<String,LuaAutoModInbox.Row> heads=inbox.firsts(Arrays.asList("reader","other"));
            assertEquals(ids[0],heads.get("reader").id);assertEquals(other,heads.get("other").id);
            inbox.plan(ids[0],"J:test");
            assertEquals(ids[1],inbox.first("reader").id);
            inbox.plan(ids[0],"");
            assertEquals(ids[0],inbox.first("reader").id);
            long reads=inbox.headCounters()[0];
            long later=add(inbox,"","reader","hash","net1","later","s:later",30,1,1,SENDER,"",0,0);
            for(int i=0;i<8;i++){
                assertEquals(ids[i],inbox.first("reader").id);
                assertTrue(inbox.remove(ids[i]));
                assertEquals(reads,inbox.headCounters()[0]);
            }
            assertEquals(ids[8],inbox.first("reader").id);
            assertEquals(reads+1,inbox.headCounters()[0]);
            inbox.plan(ids[8],"J:test");
            for(int i=9;i<ids.length;i++){
                assertEquals(ids[i],inbox.first("reader").id);
                assertTrue(inbox.remove(ids[i]));
            }
            assertEquals(later,inbox.first("reader").id);
            assertTrue(inbox.remove(later));assertNull(inbox.first("reader"));
            assertEquals(other,inbox.first("other").id);assertTrue(inbox.remove(other));
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertNull(inbox.first("reader"));assertEquals(1,inbox.journalRows("reader").size());
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void coldSmallQueuesAreReadOnceAndJournalPlanOnlyRemovesOwnRow(){
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            long a=add(inbox,"","a","hash","net","first","s:1",1,1,1,SENDER,"",0,0);
            long b=add(inbox,"","b","hash","net","second","s:2",2,1,1,SENDER,"",0,0);
            long c=add(inbox,"","a","hash","net","third","s:3",3,1,1,SENDER,"",0,0);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(a,inbox.firsts(Arrays.asList("a","b")).get("a").id);
            long queries=inbox.headCounters()[0];
            inbox.plan(a,"J:[0,\"{}\"]");
            assertEquals(c,inbox.first("a").id);
            assertEquals(b,inbox.first("b").id);
            assertEquals(queries,inbox.headCounters()[0]);
            inbox.plan(a,"");
            assertEquals(a,inbox.first("a").id);
            assertTrue(inbox.headCounters()[0]>queries);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void receiptDeletionLeavesOtherScriptsAndRowsIntact(){
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            long a=add(inbox,"","a","hash","net","one","s:1",1,1,1,SENDER,"",0,0);
            long b=add(inbox,"","b","hash","net","two","s:2",2,1,1,SENDER,"",0,0);
            long c=add(inbox,"","a","hash","net","three","s:3",3,1,1,SENDER,"",0,0);
            assertEquals(2,inbox.removeIds(java.util.Arrays.asList(a,b)));
            assertEquals(0,inbox.removeIds(java.util.Arrays.asList(a,b)));
            assertEquals(c,inbox.first("a").id);
            assertNull(inbox.first("b"));
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void failedMiddleInsertRollsBackWholeBatchBeforeRecovery() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            inbox.getWritableDatabase().execSQL("CREATE TRIGGER reject_batch BEFORE INSERT ON inbox WHEN NEW.source='s:2' BEGIN SELECT RAISE(ABORT,'temporary failure'); END");
            java.util.List<android.content.ContentValues> values=new java.util.ArrayList<>();
            for(int i=1;i<=3;i++)values.add(LuaAutoModInbox.values("","reader","hash","net","#room","Nick","text","s:"+i,100+i,1,1,
                    new LuaAutoModInbox.Payload("message","normal","s:"+i,"","",SENDER,3),"",0,0));
            long[] ids=inbox.insertBatch(values);
            assertTrue(inbox.recovering());assertEquals(3,inbox.count());
            for(long id:ids){assertEquals(id,inbox.first("reader").id);assertTrue(inbox.remove(id));}
            assertEquals(0,inbox.count());
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void batchRowsKeepFifoAndJournalPlansSurviveRestart() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaScriptStore.Script reader=script("reader","hash","reader.lua",true);
        try{
            java.util.List<android.content.ContentValues> values=new java.util.ArrayList<>();
            for(int i=0;i<3;i++)values.add(LuaAutoModInbox.values("","reader",reader.inboxKey(),"net","#room","Nick","text","s:"+i,100+i,1,1,
                    new LuaAutoModInbox.Payload("message","normal","s:"+i,"","",SENDER,3),"",0,0));
            long[] ids=inbox.insertBatch(values);
            assertEquals(3,inbox.count());assertEquals(ids[0],inbox.first("reader").id);
            inbox.plan(ids[0],"J:[0,\"{}\"]");
            assertEquals(ids[1],inbox.first("reader").id);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(0,inbox.beginSession("new",Collections.singletonList(reader)));
            assertEquals(ids[0],inbox.journalRows("reader").get(0).id);
            assertEquals(1,inbox.removeRows(inbox.journalRows("reader")));
            assertEquals(2,inbox.count());assertEquals(ids[1],inbox.first("reader").id);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void purgeJournalOutboxRemovesOnlyTheSelectedScriptNetworkScope() {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try {
            long first=add(inbox,"","reader","hash","net1","one","s:1",1,1,1,SENDER,"",0,0);
            long second=add(inbox,"","reader","hash","net2","two","s:2",2,1,1,SENDER,"",0,0);
            long other=add(inbox,"","other","hash","net1","other","s:3",3,1,1,SENDER,"",0,0);
            inbox.plan(first,"J:[0,\"net1\"]");inbox.plan(second,"J:[0,\"net2\"]");
            inbox.plan(other,"J:[0,\"other\"]");
            assertEquals(1,inbox.removeJournalRows("reader","net1"));
            assertEquals(1,inbox.journalRows("reader").size());
            assertEquals(second,inbox.journalRows("reader").get(0).id);
            assertEquals(1,inbox.removeJournalRows("reader",null));
            assertTrue(inbox.journalRows("reader").isEmpty());
            assertEquals(other,inbox.journalRows("other").get(0).id);
        } finally {inbox.close();deleteDatabase(file);}
    }

    @Test public void passiveRowsSurviveAndReapprovalCannotResurrectOldObservations() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaScriptStore.Script reader=script("reader","hash","reader.lua",true);
        LuaScriptStore.Script mod=script("mod","hash","automod_v4.lua",true);
        try{
            long passive=add(inbox,"","reader","hash","net","data","old:1",100,1,1,null,"",0,0);
            add(inbox,"old","mod","hash","net","data","old:1",100,1,1,SENDER,"",0,0);
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(1,inbox.beginSession("new",Arrays.asList(reader,mod)));
            assertEquals(1,inbox.count());
            LuaAutoModInbox.Row row=inbox.first("reader");
            assertEquals(passive,row.id);assertEquals("data",row.payload().text);assertNull(row.payload().sender);
            LuaScriptStore.Script reapproved=reader.configured(reader.serverIds,true,false,true,false,true,"");
            assertNotEquals(reader.inboxKey(),reapproved.inboxKey());
            assertEquals(1,inbox.beginSession("newer",Collections.singletonList(reapproved)));
            assertEquals(0,inbox.count());
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void failedPrimaryWriteSpillsInOrderAndSurvivesReopen() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaScriptStore.Script mod=script("script","hash","automod_v4.lua",true);
        try{
            long first=add(inbox,"s","script","hash","net","first","s:1",100,1,1,SENDER,"",0,0);
            inbox.getWritableDatabase().execSQL("CREATE TRIGGER reject_insert BEFORE INSERT ON inbox BEGIN SELECT RAISE(ABORT,'temporary failure'); END");
            long second=add(inbox,"s","script","hash","net","second","s:2",101,1,1,SENDER,"",0,0);
            assertTrue(inbox.recovering());assertTrue(second>first);
            assertEquals(-second,add(inbox,"s","script","hash","net","second","s:2",101,1,1,SENDER,"",0,0));
            inbox.plan(second,"[0,\"{}\"]");
            inbox.close();inbox=new LuaAutoModInbox(context,file);
            assertEquals(0,inbox.beginSession("s",Collections.singletonList(mod)));
            assertEquals(2,inbox.count());assertEquals(first,inbox.first("script").id);
            assertTrue(inbox.remove(first));assertEquals(second,inbox.first("script").id);
            assertEquals("second",inbox.first("script").payload().text);
            assertEquals("[0,\"{}\"]",inbox.first("script").plan);
            assertTrue(inbox.remove(second));assertEquals(0,inbox.count());
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void retryAfterBothStoresRefuseRetainsTheOriginalOrder() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaScriptStore.Script mod=script("script","hash","automod_v4.lua",true);
        try{
            long first=add(inbox,"s","script","hash","net","first","s:1",100,1,1,SENDER,"",0,0);
            String trigger="CREATE TRIGGER reject_insert BEFORE INSERT ON inbox BEGIN SELECT RAISE(ABORT,'temporary failure'); END";
            inbox.getWritableDatabase().execSQL(trigger);
            long second=add(inbox,"s","script","hash","net","second","s:2",101,1,1,SENDER,"",0,0);
            inbox.close();
            File backup=new File(file.getPath()+".recovery");
            SQLiteDatabase secondary=SQLiteDatabase.openDatabase(backup.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
            secondary.execSQL(trigger);secondary.close();
            inbox=new LuaAutoModInbox(context,file);
            assertEquals(0,inbox.beginSession("s",Collections.singletonList(mod)));
            try{
                add(inbox,"s","script","hash","net","third","s:3",102,1,1,SENDER,"",0,0);
                fail("Both failed writes must propagate to the retry worker");
            }catch(android.database.sqlite.SQLiteException expected){}
            assertEquals(2,inbox.count());
            secondary=SQLiteDatabase.openDatabase(backup.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
            secondary.execSQL("DROP TRIGGER reject_insert");secondary.close();
            long third=add(inbox,"s","script","hash","net","third","s:3",102,1,1,SENDER,"",0,0);
            assertTrue(first<second&&second<third);
            for(long id:new long[]{first,second,third}){
                assertEquals(id,inbox.first("script").id);assertTrue(inbox.remove(id));
            }
            assertEquals(0,inbox.count());
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void transientCommandNeverWritesPlaintextAndExpiresWithSession() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        LuaScriptStore.Script script=script("script","hash","reader.lua",false);
        try{
            inbox.add("s","script","hash","net","privateNick","myNick","secret-command","s:1",100,1,2,
                    new LuaAutoModInbox.Payload("command","","","ident","host",null,3),"",0,0);
            try(Cursor c=inbox.getReadableDatabase().rawQuery("SELECT channel,nick,text,sender FROM inbox",null)){
                assertTrue(c.moveToFirst());
                assertEquals("",c.getString(0));assertEquals("",c.getString(1));assertEquals("",c.getString(2));
                assertTrue(c.getString(3).startsWith("~"));assertFalse(c.getString(3).contains("secret-command"));
            }
            LuaAutoModInbox.Payload p=inbox.first("script").payload();
            assertEquals("privateNick",p.channel);assertEquals("myNick",p.nick);assertEquals("secret-command",p.text);
            assertEquals("command",p.event);assertEquals(3,p.epoch);
            assertEquals(1,inbox.beginSession("new",Collections.singletonList(script)));
            assertNull(inbox.first("script"));
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void compactionReclaimsOnlyFreePagesAndKeepsFifoIds() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            assertFalse(inbox.compactFreedPages());assertFalse(file.exists());
            inbox.setWriteAheadLoggingEnabled(false);
            SQLiteDatabase raw=inbox.getWritableDatabase();raw.execSQL("PRAGMA auto_vacuum=0");raw.execSQL("VACUUM");
            long first=add(inbox,"s","script","hash","net","old","s:1",100,1,1,SENDER,"",0,0);
            raw.execSQL("UPDATE inbox SET text=zeroblob(14*1024*1024) WHERE id=?",new Object[]{first});
            long live=add(inbox,"s","script","hash","net","keep","s:2",101,1,1,SENDER,"",0,0);
            assertTrue(inbox.remove(first));assertTrue(inbox.compactFreedPages());assertFalse(inbox.compactFreedPages());
            assertEquals(1,inbox.count());assertEquals(live,inbox.first("script").id);
            assertEquals("keep",inbox.first("script").payload().text);
            assertTrue(add(inbox,"s","script","hash","net","new","s:3",102,1,1,SENDER,"",0,0)>live);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void consentAndNetworkInvalidationAreScopedWithoutAgeExpiry() throws Exception {
        File file=file();LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            add(inbox,"s","script","obsolete","net1","old policy","s:1",100,1,1,SENDER,"",0,0);
            add(inbox,"s","script","hash","net1","old generation","s:2",200,1,2,SENDER,"",0,0);
            long c=add(inbox,"s","script","hash","net2","old observation","s:3",300,1,2,SENDER,"",0,0);
            long d=add(inbox,"s","script","hash","net1","current","s:4",500,2,2,SENDER,"",0,0);
            long other=add(inbox,"s","other","hash","net2","unrelated script","s:1",100,1,1,SENDER,"",0,0);
            assertEquals(1,inbox.beginSession("s",Arrays.asList(script("script","hash","reader.lua",true),
                    script("other","hash","reader.lua",true))));
            assertEquals(other,inbox.first("other").id);assertTrue(inbox.remove(other));
            assertEquals(1,inbox.invalidateNetwork("net1",2));assertEquals(2,inbox.count());
            assertEquals(c,inbox.first("script").id);assertEquals("old observation",inbox.first("script").payload().text);
            assertTrue(inbox.remove(c));assertEquals(d,inbox.first("script").id);
            assertEquals("current",inbox.first("script").payload().text);
        }finally{inbox.close();deleteDatabase(file);}
    }

    @Test public void schemaOneRowsUpgradeWithoutInventingMembershipOrAnchors() throws Exception {
        File file=file();SQLiteDatabase old=SQLiteDatabase.openOrCreateDatabase(file,null);
        old.execSQL("CREATE TABLE inbox(id INTEGER PRIMARY KEY AUTOINCREMENT,session TEXT NOT NULL,"
                +"script TEXT NOT NULL,hash TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"nick TEXT NOT NULL,text TEXT NOT NULL,source TEXT NOT NULL,at INTEGER NOT NULL,"
                +"generation INTEGER NOT NULL,policy INTEGER NOT NULL,sender TEXT NOT NULL,UNIQUE(script,source))");
        old.execSQL("CREATE INDEX inbox_script ON inbox(script,id)");old.execSQL("CREATE INDEX inbox_age ON inbox(at)");
        org.json.JSONArray sender=new org.json.JSONArray();for(String field:SENDER)sender.put(field);
        old.execSQL("INSERT INTO inbox(session,script,hash,server,channel,nick,text,source,at,generation,policy,sender)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",new Object[]{"previous","script","hash","net","#room","Nick",
                "old row","previous:1",100,1,2,sender.toString()});
        old.setVersion(1);old.close();
        LuaAutoModInbox inbox=new LuaAutoModInbox(context,file);
        try{
            LuaAutoModInbox.Row row=inbox.first("script");
            assertNotNull(row);assertEquals("old row",row.payload().text);
            assertEquals("",row.anchor);assertEquals(0,row.membership);assertEquals(0,row.receivedNanos);
            assertEquals("",row.plan);assertArrayEquals(SENDER,row.payload().sender);
            assertEquals(1,inbox.beginSession("new-process",Collections.emptyList()));assertEquals(0,inbox.count());
        }finally{inbox.close();deleteDatabase(file);}
    }
}
