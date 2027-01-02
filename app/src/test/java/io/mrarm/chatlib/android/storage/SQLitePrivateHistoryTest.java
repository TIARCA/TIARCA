package io.mrarm.chatlib.android.storage;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import io.mrarm.chatlib.dto.MessageInfo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SQLitePrivateHistoryTest {

    private SQLiteMessageStorageApi storage;
    private DailyHistoryFixture file;
    private File directory;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        directory = new File(context.getCacheDir(), "nick-history-" + UUID.randomUUID());
        assertTrue(directory.mkdirs());
        storage = new SQLiteMessageStorageApi(directory);
        file = new DailyHistoryFixture(storage, 1L,
                new File(directory, "messages-test.db"), false);
    }

    @After
    public void tearDown() {
        if (file != null)
            file.close(false);
        if (storage != null)
            storage.close();
        if (directory != null && directory.isDirectory()) {
            File[] children = directory.listFiles();
            if (children != null)
                for (File child : children)
                    assertTrue(child.delete());
            assertTrue(directory.delete());
        }
    }

    private void add(String nick, String text) {
        file.addMessage(nick, new MessageInfo(null, new Date(1_760_000_000_000L),
                text, MessageInfo.MessageType.NORMAL));
    }

    private void addAt(String nick, String text, long timestamp) {
        file.addMessage(nick, new MessageInfo(null, new Date(timestamp),
                text, MessageInfo.MessageType.NORMAL));
    }

    private List<String> messages(String nick) {
        MessageQueryResult result = file.getMessages(nick, -1, 0, 100, false, null);
        return result.getMessages().stream().map(MessageInfo::getMessage)
                .collect(Collectors.toList());
    }

    @Test public void synchronousWriteSealsPendingBatchWithoutWaitingForWindow() throws Exception {
        File other=new File(directory,"immediate");assertTrue(other.mkdirs());
        SQLiteMessageStorageApi batched=new SQLiteMessageStorageApi(other,60000L);
        try {
            MessageInfo first=new MessageInfo(null,new Date(),"first",MessageInfo.MessageType.NORMAL);
            MessageInfo second=new MessageInfo(null,new Date(),"second",MessageInfo.MessageType.NORMAL);
            java.util.concurrent.Future<Void> pending=batched.addMessage("#room",first,null,null);
            java.util.concurrent.Future<Void> immediate=batched.addMessageImmediate("#room",second,null,null);
            immediate.get(5,java.util.concurrent.TimeUnit.SECONDS);
            pending.get(5,java.util.concurrent.TimeUnit.SECONDS);
            List<MessageInfo> rows=batched.getMessages("#room",10,null,null,null,null).get().getMessages();
            assertEquals(2,rows.size());assertEquals("first",rows.get(0).getMessage());
            assertEquals("second",rows.get(1).getMessage());
        } finally {
            batched.dispose();
            File[] files=other.listFiles();if(files!=null)for(File f:files)assertTrue(f.delete());
            assertTrue(other.delete());
        }
    }

    @Test public void selectiveHistorySnapshotKeepsStreamsSeparateAndRepeatedMergeDeduplicates() throws Exception {
        String owner="archive-uuid/identity/7";
        storage.setPrivateHistoryRouter((channel,message)->channel.startsWith("#")?()->null:()->new PrivateHistoryScope(owner));
        storage.addMessage("Alice",new MessageInfo(null,new Date(1000),"private",MessageInfo.MessageType.NORMAL),null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS);
        storage.addMessage("#room",new MessageInfo(null,new Date(2000),"public",MessageInfo.MessageType.NORMAL),null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS);
        File snapshot=new File(directory,"selected-streams.db");
        storage.snapshotHistoryStreams(snapshot,true,true).get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(java.util.Collections.singleton(owner),SQLiteMessageStorageApi.historyOwners(snapshot));

        File importedDir=new File(directory,"imported");assertTrue(importedDir.mkdir());
        SQLiteMessageStorageApi imported=new SQLiteMessageStorageApi(importedDir);
        try {
            imported.restoreHistoryStreams(snapshot,true,false,false).get(5,java.util.concurrent.TimeUnit.SECONDS);
            imported.restoreHistoryStreams(snapshot,false,true,false).get(5,java.util.concurrent.TimeUnit.SECONDS);
            imported.restoreHistoryStreams(snapshot,true,true,false).get(5,java.util.concurrent.TimeUnit.SECONDS);
            File dbFile=new File(importedDir,SQLiteMessageStorageFile.FILE_NAME);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    dbFile.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor c=db.rawQuery("SELECT stream,count(*) FROM tiarca_history GROUP BY stream ORDER BY stream",null)) {
                assertTrue(c.moveToFirst());assertEquals("c:#room",c.getString(0));assertEquals(1,c.getInt(1));
                assertTrue(c.moveToNext());assertEquals("p",c.getString(0));assertEquals(1,c.getInt(1));assertFalse(c.moveToNext());
            }
        } finally {
            imported.dispose();File[] files=importedDir.listFiles();if(files!=null)for(File f:files)f.delete();importedDir.delete();
        }
        snapshot.delete();
    }

    @Test public void historySnapshotAllowsPrivacyRedactedPvtTombstones() throws Exception {
        PrivateHistoryScope owner=new PrivateHistoryScope("archive-uuid/identity/7");
        long id=file.addMessage("Alice",new MessageInfo(null,new Date(1000),"redacted",
                MessageInfo.MessageType.NORMAL),owner);
        file.removeMessageRange("Alice",id,id,owner);
        File snapshot=new File(directory,"redacted-pvt.db");
        file.store.snapshotStreams(snapshot,true,false);
        SQLiteMessageStorageApi.validateHistorySnapshot(snapshot);
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                snapshot.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT stream,type,private_owner,text FROM tiarca_history",null)) {
            assertTrue(c.moveToFirst());
            assertEquals("p",c.getString(0));assertEquals(-1,c.getInt(1));
            assertEquals("",c.getString(2));assertEquals(null,c.getString(3));
            assertFalse(c.moveToNext());
        }
        assertTrue(SQLiteMessageStorageApi.historyOwners(snapshot).isEmpty());
        snapshot.delete();
    }

    @Test public void activeRowsWithInvalidOwnersHaveSpecificSnapshotRejection() throws Exception {
        PrivateHistoryScope owner=new PrivateHistoryScope("archive-uuid/identity/7");
        long id=file.addMessage("Alice",new MessageInfo(null,new Date(1000),"active",
                MessageInfo.MessageType.NORMAL),owner);
        android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.path.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
        try {db.execSQL("UPDATE tiarca_history SET private_owner='' WHERE stream='p' AND _id=?",
                new Object[]{id});} finally {db.close();}
        try {
            SQLiteMessageStorageApi.validateHistorySnapshot(file.path);
            org.junit.Assert.fail("Active private row without an owner must be rejected");
        } catch(SQLiteMessageStorageFile.SnapshotValidationException expected) {
            assertEquals("HISTORY_PRIVATE_OWNER_MISSING",expected.reasonCode());
        }
    }

    @Test public void populatedSnapshotsRemainValidWhileWritesAreQueued() throws Exception {
        String owner="archive-uuid/identity/9";
        storage.setPrivateHistoryRouter((channel,message)->channel.startsWith("#")?()->null:
                ()->new PrivateHistoryScope(owner));
        java.util.concurrent.ExecutorService writer=java.util.concurrent.Executors.newSingleThreadExecutor();
        java.util.concurrent.CountDownLatch start=new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.concurrent.Future<?> writes=writer.submit(()->{
                try {
                    start.await();
                    for(int i=0;i<40;i++)storage.addMessage("Peer",new MessageInfo(null,new Date(1000+i),
                            "message-"+i,MessageInfo.MessageType.NORMAL),null,null)
                            .get(15,java.util.concurrent.TimeUnit.SECONDS);
                } catch(Exception error){throw new RuntimeException(error);}
            });
            start.countDown();
            for(int i=0;i<4;i++) {
                File snapshot=new File(directory,"concurrent-"+i+".db");
                storage.snapshotHistoryStreams(snapshot,true,false).get(15,java.util.concurrent.TimeUnit.SECONDS);
                SQLiteMessageStorageApi.validateHistorySnapshot(snapshot);
                snapshot.delete();
            }
            writes.get(45,java.util.concurrent.TimeUnit.SECONDS);
            File finalSnapshot=new File(directory,"concurrent-final.db");
            storage.snapshotHistoryStreams(finalSnapshot,true,false).get(15,java.util.concurrent.TimeUnit.SECONDS);
            SQLiteMessageStorageApi.validateHistorySnapshot(finalSnapshot);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    finalSnapshot.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor c=db.rawQuery("SELECT count(*) FROM tiarca_history WHERE stream='p' AND type<>-1",null)) {
                assertTrue(c.moveToFirst());assertEquals(40,c.getInt(0));
            }
            finalSnapshot.delete();
        } finally {writer.shutdownNow();}
    }

    @Test public void queuedMessageKeepsItsAdmissionDayAcrossCalendarChanges() throws Exception {
        java.util.TimeZone original=java.util.TimeZone.getDefault();
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Future<Void> pending;
        long day;
        storage.queuePrivateTransition(()->{
            try {release.await();}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT+14:00"));
            java.util.Calendar c=java.util.Calendar.getInstance();
            day=c.get(java.util.Calendar.DATE)+c.get(java.util.Calendar.MONTH)*32L
                    +c.get(java.util.Calendar.YEAR)*384L;
            pending=storage.addMessage("#room",new MessageInfo(null,new Date(),"queued",
                    MessageInfo.MessageType.NORMAL),null,null);
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT-12:00"));
            release.countDown();
            pending.get(10,java.util.concurrent.TimeUnit.SECONDS);
            io.mrarm.chatlib.dto.MessageId id=storage.getMessages("#room",1,null,null,null,null)
                    .get().getMessageIds().get(0);
            assertEquals(day,((SQLiteMessageStorageApi.MyMessageId)id).fileDateId);
        } finally {
            release.countDown();
            java.util.TimeZone.setDefault(original);
        }
    }

    @Test public void serialBackgroundWritesDoNotWaitForAnImpossibleBatch() throws Exception {
        // ChannelData.addMessage waits on each write before reading the next IRC event.
        java.lang.reflect.Field background=io.mrarm.irc.IRCApplication.class.getDeclaredField("background");
        background.setAccessible(true);
        boolean previous=background.getBoolean(null);
        background.setBoolean(null,true);
        try {
            long[] before=SQLiteMessageStorageApi.performanceCounters();
            for(int i=0;i<20;i++)storage.addMessage("#room",new MessageInfo(null,new Date(),"row"+i,
                    MessageInfo.MessageType.NORMAL),null,null).get(5,java.util.concurrent.TimeUnit.SECONDS);
            long[] after=SQLiteMessageStorageApi.performanceCounters();
            assertEquals(20,after[0]-before[0]);
            assertEquals(20,after[1]-before[1]);
            assertEquals(0,after[2]-before[2]);
            assertEquals("No artificial writer waits",0,after[6]-before[6]);
            assertEquals(20,storage.getMessages("#room",50,null,null,null,null).get().getMessages().size());
        } finally {background.setBoolean(null,previous);}
    }

    @Test public void explicitMultiChannelWriteCommitsOnceAndPreservesEachEvent() throws Exception {
        MessageInfo event=new MessageInfo(null,new Date(),"quit",MessageInfo.MessageType.QUIT);
        java.util.List<io.mrarm.chatlib.message.WritableMessageStorageApi.Write> writes=new java.util.ArrayList<>();
        for(String channel:java.util.Arrays.asList("#one","#two","#three"))
            writes.add(new io.mrarm.chatlib.message.WritableMessageStorageApi.Write(channel,event));
        long[] before=SQLiteMessageStorageApi.performanceCounters();
        storage.addMessages(writes).get(5,java.util.concurrent.TimeUnit.SECONDS);
        long[] after=SQLiteMessageStorageApi.performanceCounters();
        assertEquals(1,after[0]-before[0]);
        assertEquals(3,after[1]-before[1]);
        assertEquals(1,after[2]-before[2]);
        for(String channel:java.util.Arrays.asList("#one","#two","#three")) {
            java.util.List<MessageInfo> rows=storage.getMessages(channel,10,null,null,null,null).get().getMessages();
            assertEquals(1,rows.size());
            assertEquals(MessageInfo.MessageType.QUIT,rows.get(0).getType());
        }
    }

    @Test public void writeBatchRespectsReadAndPrivateTransitionBarriers() throws Exception {
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        storage.queuePrivateTransition(()->{
            try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
        try{
            long[] before=SQLiteMessageStorageApi.performanceCounters();
            java.util.List<java.util.concurrent.Future<Void>> writes=new java.util.ArrayList<>();
            for(int i=0;i<20;i++)writes.add(storage.addMessage("#room",new MessageInfo(null,new Date(),"row"+i,
                    MessageInfo.MessageType.NORMAL),null,null));
            java.util.concurrent.Future<io.mrarm.chatlib.dto.MessageList> read=storage.getMessages("#room",50,null,null,null,null);
            writes.add(storage.addMessage("#ROOM",new MessageInfo(null,new Date(),"later",MessageInfo.MessageType.NORMAL),null,null));
            release.countDown();
            assertEquals(20,read.get().getMessages().size());
            for(java.util.concurrent.Future<Void> write:writes)write.get();
            io.mrarm.chatlib.dto.MessageList finalRows=storage.getMessages("#room",50,null,null,null,null).get();
            assertEquals(21,finalRows.getMessages().size());
            assertEquals("later",finalRows.getMessages().get(20).getMessage());
            long[] after=SQLiteMessageStorageApi.performanceCounters();
            assertEquals("Queued writes share one transaction before read barrier",2,after[0]-before[0]);
            assertEquals(21,after[1]-before[1]);
            assertEquals(1,after[2]-before[2]);
        }finally{release.countDown();}
    }

    @Test public void batchIdsFollowSqliteStreamCollationAndRollbackIsAtomic(){
        MessageInfo m=new MessageInfo(null,new Date(1000),"message",MessageInfo.MessageType.NORMAL);
        long day=1;
        long[] ids=file.store.addBatch(java.util.Arrays.asList(
                new SQLiteMessageStorageFile.Write(day,"#Room",m,null),
                new SQLiteMessageStorageFile.Write(day,"#ROOM",m,null),
                new SQLiteMessageStorageFile.Write(day,"#other",m,null),
                new SQLiteMessageStorageFile.Write(day,"#room",m,null)));
        org.junit.Assert.assertArrayEquals(new long[]{1,2,1,3},ids);
        try{
            file.store.addBatch(java.util.Arrays.asList(
                    new SQLiteMessageStorageFile.Write(day,"#room",m,null),
                    new SQLiteMessageStorageFile.Write(day,"#room",null,null)));
            org.junit.Assert.fail("Expected atomic rollback");
        }catch(SQLiteMessageStorageFile.BatchRollback expected){}
        assertEquals(4,file.store.addMessage(day,"#room",m,null));
    }

    @Test public void inventoryVisitsEveryLogicalDayAndPreservesTotals() {
        PrivateHistoryScope owner=new PrivateHistoryScope("owner");
        MessageInfo message=new MessageInfo(null,new Date(1000),"message",MessageInfo.MessageType.NORMAL);
        for(int day=1;day<=600;day++){
            file.store.addMessage(day,"#room",message,null);
            file.store.addMessage(day,"Nick"+day,message,owner);
        }
        for(boolean privateRows:new boolean[]{false,true}){
            java.util.concurrent.atomic.AtomicInteger seen=new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicLong total=new java.util.concurrent.atomic.AtomicLong();
            file.store.inventory(privateRows,slice->{
                assertEquals(seen.incrementAndGet(),slice.day);
                assertEquals(privateRows?"owner":"#room",slice.entry.owner);
                assertEquals(1,slice.entry.messages);
                total.addAndGet(slice.entry.messages);
            });
            assertEquals(600,seen.get());
            assertEquals(600,total.get());
        }
    }

    @Test public void privatePeerMetadataTracksLatestMessageWithoutChangingHistoryIds() {
        PrivateHistoryScope owner=new PrivateHistoryScope("owner");
        long first=file.addMessage("Alice",new MessageInfo(null,new Date(2000),"first",
                MessageInfo.MessageType.NORMAL),owner);
        long second=file.addMessage("Bob",new MessageInfo(null,new Date(3000),"second",
                MessageInfo.MessageType.NORMAL),owner);
        long third=file.addMessage("OldNick",new MessageInfo(null,new Date(1000),"older",
                MessageInfo.MessageType.NORMAL),owner);
        assertEquals(first+1,second);
        assertEquals(second+1,third);
        assertEquals("Bob",file.privateHistoryEntries().get(0).nick);
        assertEquals(3,file.getMessages("Bob",-1,0,10,false,null,owner).getMessages().size());
        file.addMessage("NewNick",new MessageInfo(null,new Date(3000),"same timestamp",
                MessageInfo.MessageType.NORMAL),owner);
        assertEquals("NewNick",file.privateHistoryEntries().get(0).nick);
        file.close(false);
        assertEquals(third+2,file.addMessage("NewNick",new MessageInfo(null,new Date(4000),"reopen",
                MessageInfo.MessageType.NORMAL),owner));
    }

    @Test public void outgoingUpdateReplacesRowAndDoesNotResurrectDeletedMessage() {
        MessageInfo local = new MessageInfo(null, new Date(), "hello", MessageInfo.MessageType.NORMAL)
                .withDelivery(MessageInfo.DeliveryState.PENDING, "local-id", null);
        long id = file.addMessage("Mario", local);
        MessageInfo.Builder echoBuilder = new MessageInfo.Builder(null, "hello", MessageInfo.MessageType.NORMAL);
        echoBuilder.setIrcMessageId("server-id");
        MessageInfo echo = echoBuilder.build().withDelivery(MessageInfo.DeliveryState.CONFIRMED, "local-id", null);
        assertTrue(file.updateOutgoingMessage("Mario", id, local, echo));
        List<MessageInfo> rows = file.getMessages("Mario", -1, 0, 100, false, null).getMessages();
        assertEquals(1, rows.size());
        assertEquals("server-id", rows.get(0).getIrcMessageId());
        assertEquals(MessageInfo.DeliveryState.CONFIRMED, rows.get(0).getDeliveryState());
        file.removeMessage("Mario", id);
        assertTrue(!file.updateOutgoingMessage("Mario", id, echo, local));
    }
    @Test public void legacyUpgradeDropsEveryOldMessageTableButPreservesNewPvt() {
        add("Marylean","old private");
        add("Marylean_away","old alias");
        add("NickServ","old service");
        add("#amicizia","old channel");
        add("&local","old local channel");
        add("ambiguous:name","old ambiguous target");
        PrivateHistoryScope owner=new PrivateHistoryScope("account/1");
        file.addMessage("Marylean",new MessageInfo(null,new Date(),"new private",MessageInfo.MessageType.NORMAL),owner);
        file.close(false);
        File dbFile=new File(directory,"messages-test.db");
        DailyHistoryFixture.exportV4(dbFile);
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            legacyFixture(db,2);
        }
        File unified=new File(directory,"converted.db");
        file=new DailyHistoryFixture(storage,1L,unified,false);
        assertEquals(6,file.store.importDaily(dbFile,1L));
        assertTrue(!dbFile.exists());
        assertEquals("new private",file.getMessages("Marylean",-1,0,10,false,null,owner).getMessages().get(0).getMessage());
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                unified.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor c=db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND substr(lower(name),1,9)='messages_'",null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0,c.getInt(0));
        }
        add("#amicizia","new channel");
        assertTrue(!dbFile.exists());
        assertEquals(java.util.Collections.singletonList("new channel"),messages("#amicizia"));
    }

    /** Build the actual previous layout, not merely a current DB with an old version number. */
    private static void legacyFixture(android.database.sqlite.SQLiteDatabase db,int version) {
        String columns="_id,sender_data,sender_uuid,date,text,type,extra";
        String definition=" (_id INTEGER PRIMARY KEY,sender_data TEXT,sender_uuid BLOB,date INTEGER,"
                +"text TEXT,type INTEGER,extra TEXT";
        db.beginTransaction();
        try {
            try(android.database.Cursor streams=db.rawQuery(
                    "SELECT DISTINCT stream FROM tiarca_history WHERE stream<>'p'",null)) {
                while(streams.moveToNext()) {
                    String stream=streams.getString(0);
                    String table=android.database.DatabaseUtils.sqlEscapeString("messages_"+stream.substring(2));
                    db.execSQL("CREATE TABLE "+table+definition+")");
                    db.execSQL("INSERT INTO "+table+" ("+columns+") SELECT "+columns+
                            " FROM tiarca_history WHERE stream=?",new Object[]{stream});
                }
            }
            db.execSQL("CREATE TABLE tiarca_private_history_v2"+definition+",private_owner TEXT NOT NULL)");
            db.execSQL("INSERT INTO tiarca_private_history_v2 ("+columns+",private_owner) SELECT "
                    +columns+",private_owner FROM tiarca_history WHERE stream='p'");
            db.execSQL("DROP TABLE tiarca_history");
            db.setVersion(version);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    @Test public void v3MigrationPreservesIdsNamespacesAndHighWaterMarks() {
        PrivateHistoryScope first=new PrivateHistoryScope("owner-a"),second=new PrivateHistoryScope("owner-b");
        MessageInfo m=new MessageInfo(null,new Date(),"message",MessageInfo.MessageType.NORMAL);
        long pub=file.addMessage("#Room",m);
        long other=file.addMessage("#other",m);
        long pvt=file.addMessage("peer",m,first);
        long high=file.addMessage("peer",m,second);
        file.deletePrivateOwners(java.util.Collections.singleton(second.owner));
        file.close(false);
        File dbFile=new File(directory,"messages-test.db");
        DailyHistoryFixture.exportV4(dbFile);
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            legacyFixture(db,3);
        }
        file=new DailyHistoryFixture(storage,1L,new File(directory,"converted.db"),false);
        assertEquals(0,file.store.importDaily(dbFile,1L));
        assertTrue(!dbFile.exists());
        assertEquals(new SQLiteMessageStorageApi.MyMessageId(1L,(int)pub),
                file.getMessages("#ROOM",-1,0,10,false,null).getMessageIds().get(0));
        assertEquals(new SQLiteMessageStorageApi.MyMessageId(1L,(int)other),
                file.getMessages("#other",-1,0,10,false,null).getMessageIds().get(0));
        assertEquals(new SQLiteMessageStorageApi.MyMessageId(1L,(int)pvt,first),
                file.getMessages("renamed",-1,0,10,false,null,first).getMessageIds().get(0));
        assertTrue(file.getMessages("peer",-1,0,10,false,null,second).getMessages().isEmpty());
        assertTrue(file.addMessage("peer",m,first)>high);
        assertTrue(file.addMessage("#room",m)>pub);
    }

    @Test public void privateRowsAreOwnedByIdentityNotNickname() throws Exception {
        java.util.Map<String,PrivateHistoryScope> scopes=new java.util.HashMap<>();
        scopes.put("Marylean",new PrivateHistoryScope("account/1"));
        scopes.put("Marylean_away",new PrivateHistoryScope("account/1"));
        storage.setPrivateHistoryRouter((nick,message)->()->scopes.get(nick));
        storage.addMessage("Marylean",new MessageInfo(null,new Date(),"old",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("Marylean_away",new MessageInfo(null,new Date(),"new",MessageInfo.MessageType.NORMAL),null,null).get();
        io.mrarm.chatlib.dto.MessageList all=storage.getMessages("Marylean_away",10,null,null,null,null).get();
        assertEquals(2,all.getMessages().size());
        assertEquals("old",all.getMessages().get(0).getMessage());
        scopes.put("Marylean",new PrivateHistoryScope("account/2"));
        assertTrue(storage.getMessages("Marylean",10,null,null,null,null).get().getMessages().isEmpty());
        storage.addMessage("Marylean",new MessageInfo(null,new Date(),"other",MessageInfo.MessageType.NORMAL),null,null).get();
        assertEquals(2,storage.getMessages("Marylean_away",10,null,null,null,null).get().getMessages().size());
        assertEquals("other",storage.getMessages("Marylean",10,null,null,null,null).get().getMessages().get(0).getMessage());
        storage.addMessage("#channel",new MessageInfo(null,new Date(),"channel",MessageInfo.MessageType.NORMAL),null,null).get();
        assertEquals("channel",storage.getMessages("#channel",10,null,null,null,null).get().getMessages().get(0).getMessage());
    }

    @Test public void relatedPrivateOwnersAreProjectedWithoutCopyingRows() {
        PrivateHistoryScope one=new PrivateHistoryScope("node/1");
        PrivateHistoryScope two=new PrivateHistoryScope("node/2",java.util.Collections.singletonList("node/1"));
        MessageInfo m=new MessageInfo(null,new Date(),"one",MessageInfo.MessageType.NORMAL);
        long first=file.addMessage("nick",m,one);
        file.addMessage("nick2",new MessageInfo(null,new Date(),"two",MessageInfo.MessageType.NORMAL),two);
        assertEquals(2,file.getMessages("nick2",-1,0,10,false,null,two).getMessages().size());
        assertEquals(1,file.getMessages("nick",-1,0,10,false,null,one).getMessages().size());
        file.removeMessageRange("nick2",first,first,new PrivateHistoryScope("node/2"));
        assertEquals(1,file.getMessages("nick",-1,0,10,false,null,one).getMessages().size());
    }

    @Test public void publicHistoryInventoryAndExpiryPreserveOtherHistoriesAndMessageIds() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick==null||nick.startsWith("#")
                ||nick.startsWith("~")?null:new PrivateHistoryScope(nick));
        long now=System.currentTimeMillis(),old=now-40L*86400000;
        storage.addMessage("#old",new MessageInfo(null,new Date(old),"old",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("#OLD",new MessageInfo(null,new Date(now),"event",MessageInfo.MessageType.PRIVATE_PRESENCE_OFFLINE),null,null).get();
        storage.addMessage("#protected",new MessageInfo(null,new Date(old),"keep",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("~custom",new MessageInfo(null,new Date(now),"recent",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("peer",new MessageInfo(null,new Date(now),"private",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage(null,new MessageInfo(null,new Date(now),"console",MessageInfo.MessageType.NORMAL),null,null).get();
        java.util.Map<String,PrivateHistoryEntry> rows=storage.listChannelHistories().get();
        assertEquals(4,rows.size());
        assertEquals(old,rows.get("#old").lastMessage);
        assertEquals(1,rows.get("#old").messages);
        assertEquals(Integer.valueOf(1),storage.deleteChannelHistories(java.util.Collections.emptySet(),
                now-30L*86400000,()->java.util.Collections.singleton("#protected")).get());
        assertTrue(storage.getMessages("#old",10,null,null,null,null).get().getMessages().isEmpty());
        assertEquals(3,storage.listChannelHistories().get().size());
        assertEquals(1,storage.listPrivateHistories().get().size());
        assertEquals("keep",storage.getMessages("#protected",10,null,null,null,null).get().getMessages().get(0).getMessage());
        assertEquals("recent",storage.getMessages("~custom",10,null,null,null,null).get().getMessages().get(0).getMessage());
        assertEquals(Integer.valueOf(1),storage.deleteChannelHistories(java.util.Collections.singleton("#protected"),
                0,()->java.util.Collections.singleton("#protected")).get());
        storage.addMessage("#old",new MessageInfo(null,new Date(now),"new",MessageInfo.MessageType.NORMAL),null,null).get();
        assertEquals("new",storage.getMessages("#old",10,null,null,null,null).get().getMessages().get(0).getMessage());
        assertEquals("private",storage.getMessages("peer",10,null,null,null,null).get().getMessages().get(0).getMessage());
    }

    @Test public void publicDeletionDoesNotReuseLiveRowIdentifiers() {
        long first=file.addMessage("#room",new MessageInfo(null,new Date(),"old",MessageInfo.MessageType.NORMAL));
        file.deleteHistories(java.util.Collections.singleton("#room"),java.util.Collections.emptySet());
        long next=file.addMessage("#room",new MessageInfo(null,new Date(),"new",MessageInfo.MessageType.NORMAL));
        assertTrue(next>first);
        assertEquals(java.util.Collections.singletonList("new"),messages("#room"));
    }

    @Test public void quotasTrimOldSlicesAndPreserveTodaysMessagesAndProtectedHistories() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick.startsWith("#")?null:new PrivateHistoryScope(nick));
        long old=System.currentTimeMillis()-86400000L,now=System.currentTimeMillis();
        for(String target:new String[]{"#old","#protected","#active","oldPeer","protectedPeer"})
            storage.addMessage(target,new MessageInfo(null,new Date(old),"old",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.close();
        java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("'messages-'yyyy-MM-dd'.db'",java.util.Locale.getDefault());
        File today=new File(directory,SQLiteMessageStorageFile.FILE_NAME);
        java.util.Calendar yesterday=java.util.Calendar.getInstance();yesterday.add(java.util.Calendar.DAY_OF_MONTH,-1);
        moveToYesterday(today,yesterday);
        storage.open();
        storage.addMessage("#active",new MessageInfo(null,new Date(now),"new",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("oldPeer",new MessageInfo(null,new Date(now),"new private",MessageInfo.MessageType.NORMAL),null,null).get();
        java.util.function.Function<java.util.Map<String,PrivateHistoryEntry>,java.util.List<java.util.Set<String>>> groups=
                entries->entries.keySet().stream().map(java.util.Collections::singleton).collect(Collectors.toList());
        java.util.List<SQLiteMessageStorageApi.QuotaSegment> segments=storage.listQuotaSegments(
                java.util.Collections::emptySet,java.util.Collections::emptySet,groups).get();
        assertEquals(5,segments.size());
        long beforeQuota=storage.databaseOpenCount();
        assertEquals(Integer.valueOf(3),storage.deleteQuotaSegments(segments,
                ()->java.util.Collections.singleton("#protected"),()->java.util.Collections.singleton("protectedPeer"),groups).get());
        // Both logical days share the already open database.
        assertEquals(0L,storage.databaseOpenCount()-beforeQuota);
        assertEquals(2,storage.listChannelHistories().get().size());
        assertEquals(2,storage.listPrivateHistories().get().size());
        assertEquals(java.util.Collections.singletonList("new"),storage.getMessages("#active",10,null,null,null,null).get()
                .getMessages().stream().map(MessageInfo::getMessage).collect(Collectors.toList()));
        assertEquals(java.util.Collections.singletonList("new private"),storage.getMessages("oldPeer",10,null,null,null,null).get()
                .getMessages().stream().map(MessageInfo::getMessage).collect(Collectors.toList()));
        assertTrue(storage.listQuotaSegments(()->java.util.Collections.singleton("#protected"),
                ()->java.util.Collections.singleton("protectedPeer"),groups).get().isEmpty());
        int histories=storage.listChannelHistories().get().size()+storage.listPrivateHistories().get().size();
        assertEquals(Integer.valueOf(histories),storage.clearHistories().get());
        assertTrue(storage.listChannelHistories().get().isEmpty());
        assertTrue(storage.listPrivateHistories().get().isEmpty());
        assertTrue(today.exists());
        assertEquals(1,unifiedFileCount());
    }

    @Test public void perHistoryLimitsTrimOnlyOldUnprotectedSlices() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick.startsWith("#")?null:new PrivateHistoryScope(nick));
        long yesterday=System.currentTimeMillis()-86400000L;
        for(String target:new String[]{"#large","#protected","#unlimited","peer","protectedPeer"})
            storage.addMessage(target,new MessageInfo(null,new Date(yesterday),"older text",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.close();
        java.util.Calendar previous=java.util.Calendar.getInstance();previous.add(java.util.Calendar.DAY_OF_MONTH,-1);
        moveToYesterday(new File(directory,SQLiteMessageStorageFile.FILE_NAME),previous);
        storage.open();
        storage.addMessage("#large",new MessageInfo(null,new Date(),"today",MessageInfo.MessageType.NORMAL),null,null).get();
        java.util.function.Function<java.util.Map<String,PrivateHistoryEntry>,java.util.List<java.util.Set<String>>> groups=
                entries->entries.keySet().stream().map(java.util.Collections::singleton).collect(Collectors.toList());
        assertEquals(Integer.valueOf(2),storage.enforceHistorySizeLimits(1,1,
                ()->new java.util.HashSet<>(java.util.Arrays.asList("#protected","#unlimited")),
                ()->java.util.Collections.singleton("protectedPeer"),groups).get());
        assertEquals(java.util.Collections.singletonList("today"),storage.getMessages("#large",10,null,null,null,null).get()
                .getMessages().stream().map(MessageInfo::getMessage).collect(Collectors.toList()));
        assertTrue(storage.listChannelHistories().get().containsKey("#protected"));
        assertTrue(storage.listPrivateHistories().get().containsKey("protectedPeer"));
        assertEquals(Integer.valueOf(0),storage.enforceHistorySizeLimits(0,0,
                java.util.Collections::emptySet,java.util.Collections::emptySet,groups).get());
    }

    @Test public void perHistoryLimitsApplyToLinkedOwnersAndProtectTheWholeGroup() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->new PrivateHistoryScope(nick));
        long old=System.currentTimeMillis()-86400000L;
        for(String target:new String[]{"first","second"})
            storage.addMessage(target,new MessageInfo(null,new Date(old),"older text",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.close();
        java.util.Calendar previous=java.util.Calendar.getInstance();previous.add(java.util.Calendar.DAY_OF_MONTH,-1);
        moveToYesterday(new File(directory,SQLiteMessageStorageFile.FILE_NAME),previous);
        storage.open();
        java.util.Map<String,PrivateHistoryEntry> entries=storage.listPrivateHistories().get();
        long max=Math.max(entries.get("first").bytes,entries.get("second").bytes);
        java.util.function.Function<java.util.Map<String,PrivateHistoryEntry>,java.util.List<java.util.Set<String>>> group=
                ignored->java.util.Collections.singletonList(new java.util.HashSet<>(java.util.Arrays.asList("first","second")));
        assertEquals(Integer.valueOf(0),storage.enforceHistorySizeLimits(0,max,
                java.util.Collections::emptySet,()->java.util.Collections.singleton("first"),group).get());
        assertEquals(2,storage.listPrivateHistories().get().size());
        assertEquals(Integer.valueOf(1),storage.enforceHistorySizeLimits(0,max,
                java.util.Collections::emptySet,java.util.Collections::emptySet,group).get());
        assertEquals(1,storage.listPrivateHistories().get().size());
    }

    @Test public void wholeHistoryClearPublishesEmptyInventoriesAndExactCount() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick.startsWith("#")?null:new PrivateHistoryScope(nick));
        java.util.Set<String> channels=new java.util.HashSet<>(),owners=new java.util.HashSet<>();
        storage.setChannelInventoryListener(values->{channels.clear();channels.addAll(values);});
        storage.setPrivateHistoryListeners(scope->owners.add(scope.owner),values->{owners.clear();owners.addAll(values);});
        for(String target:new String[]{"#one","#two","peer1","peer2"})
            for(int i=0;i<3;i++)storage.addMessage(target,new MessageInfo(null,new Date(),"row",
                    MessageInfo.MessageType.NORMAL),null,null).get();
        storage.listChannelHistories().get();
        assertEquals(2,channels.size());assertEquals(2,owners.size());
        assertEquals(Integer.valueOf(4),storage.clearHistories().get());
        assertTrue(channels.isEmpty());assertTrue(owners.isEmpty());
        assertEquals(Integer.valueOf(0),storage.clearHistories().get());
    }

    @Test public void deletingLastPrivateMessageReleasesItsInventoryReference() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->new PrivateHistoryScope("owner"));
        java.util.Set<String> retained=new java.util.HashSet<>();
        storage.setPrivateHistoryListeners(scope->retained.add(scope.owner),owners->{retained.clear();retained.addAll(owners);});
        storage.addMessage("peer",new MessageInfo(null,new Date(),"message",MessageInfo.MessageType.NORMAL),null,null).get();
        assertTrue(retained.contains("owner"));
        io.mrarm.chatlib.dto.MessageList messages=storage.getMessages("peer",10,null,null,null,null).get();
        storage.deleteMessages("peer",messages.getMessageIds(),null,null).get();
        assertTrue(retained.isEmpty());
        assertTrue(storage.listPrivateHistories().get().isEmpty());
    }

    @Test public void migrationCompletionIsInvalidatedWhenStorageReopens() throws Exception {
        long now=System.currentTimeMillis();
        storage.addMessage("#room",new MessageInfo(null,new Date(now),"old",MessageInfo.MessageType.NORMAL),null,null).get();
        assertEquals(Integer.valueOf(0),storage.resetLegacyHistories(null,null).get());
        assertEquals(Integer.valueOf(0),storage.resetLegacyHistories(null,null).get());
        storage.close();
        java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("'messages-'yyyy-MM-dd'.db'",java.util.Locale.getDefault());
        File today=new File(directory,SQLiteMessageStorageFile.FILE_NAME);
        DailyHistoryFixture.exportV4(today);
        try(android.database.sqlite.SQLiteDatabase raw=android.database.sqlite.SQLiteDatabase.openDatabase(
                today.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            legacyFixture(raw,2);
        }
        assertTrue(today.renameTo(new File(directory,format.format(new Date(now)))));
        storage.open();
        assertEquals(Integer.valueOf(1),storage.resetLegacyHistories(null,null).get());
        assertTrue(storage.getMessages("#room",10,null,null,null,null).get().getMessages().isEmpty());
        assertEquals(Integer.valueOf(0),storage.resetLegacyHistories(null,null).get());
    }

    @Test public void scanHistoryTraversesMoreThan5000RowsAndOlderDailyFiles() throws Exception {
        long now=System.currentTimeMillis();
        storage.addMessage("#room",new MessageInfo(null,new Date(now),"old target",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.close();
        java.text.SimpleDateFormat format=new java.text.SimpleDateFormat("'messages-'yyyy-MM-dd'.db'",java.util.Locale.getDefault());
        File today=new File(directory,SQLiteMessageStorageFile.FILE_NAME);
        java.util.Calendar yesterday=java.util.Calendar.getInstance();
        yesterday.add(java.util.Calendar.DAY_OF_MONTH,-1);
        moveToYesterday(today,yesterday);
        storage.open();
        storage.addMessage("#room",new MessageInfo(null,new Date(now),"new target",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.close();
        // Insert a large synthetic batch in a transaction, using the actual
        // persisted schema and serialization of the row created above.
        try(android.database.sqlite.SQLiteDatabase raw=android.database.sqlite.SQLiteDatabase.openDatabase(
                today.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            raw.beginTransaction();
            try {
                for(int i=0;i<5200;i++)raw.execSQL("INSERT INTO tiarca_history"
                        +"(stream,day,_id,sender_data,sender_uuid,date,text,type,extra,private_owner)"
                        +" SELECT stream,day,?,sender_data,sender_uuid,date,'ordinary',type,extra,private_owner"
                        +" FROM tiarca_history WHERE stream='c:#room' AND day=(SELECT max(day) FROM tiarca_history) AND _id=1",new Object[]{i+2});
                raw.setTransactionSuccessful();
            } finally {raw.endTransaction();}
        }
        storage.open();
        java.util.List<String> targets=new java.util.ArrayList<>();
        java.util.Set<String> ids=new java.util.HashSet<>();
        java.util.concurrent.CompletableFuture<Void> done=new java.util.concurrent.CompletableFuture<>();
        storage.scanHistory("#room",null,true,()->false,(id,message)->{
            assertTrue(ids.add(id.toString()));
            if(message.getMessage().contains("target"))targets.add(message.getMessage());
            return true;
        },()->done.complete(null),done::completeExceptionally);
        done.get(30,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(5202,ids.size());
        assertEquals(java.util.Arrays.asList("new target","old target"),targets);
        java.util.concurrent.CompletableFuture<Void> early=new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.atomic.AtomicInteger visited=new java.util.concurrent.atomic.AtomicInteger();
        storage.scanHistory("#room",null,true,()->false,(id,message)->{
            visited.incrementAndGet();return !"new target".equals(message.getMessage());
        },()->early.complete(null),early::completeExceptionally);
        early.get(30,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(5201,visited.get());
    }

    @Test public void scanHistoryRejectsChangingPrivateViewAndPublicLookupOfPrivateRows() throws Exception {
        java.util.concurrent.atomic.AtomicReference<PrivateHistoryScope> owner=
                new java.util.concurrent.atomic.AtomicReference<>(new PrivateHistoryScope("owner-a"));
        storage.setPrivateHistoryRouter((nick,message)->owner::get);
        storage.addMessage("peer",new MessageInfo(null,new Date(),"first owner",MessageInfo.MessageType.NORMAL),null,null).get();
        owner.set(new PrivateHistoryScope("owner-b"));
        storage.addMessage("peer",new MessageInfo(null,new Date(),"second owner",MessageInfo.MessageType.NORMAL),null,null).get();
        owner.set(new PrivateHistoryScope("owner-a"));
        java.util.concurrent.CompletableFuture<Exception> rejected=new java.util.concurrent.CompletableFuture<>();
        java.util.List<String> observed=new java.util.ArrayList<>();
        storage.scanHistory("peer",null,false,()->false,(id,message)->{
            observed.add(message.getMessage());
            owner.set(new PrivateHistoryScope("owner-b"));return true;
        },()->rejected.completeExceptionally(new AssertionError("Changed scope accepted")),rejected::complete);
        assertTrue(rejected.get(10,java.util.concurrent.TimeUnit.SECONDS).getMessage().contains("view changed"));
        assertEquals(java.util.Collections.singletonList("first owner"),observed);
        java.util.concurrent.CompletableFuture<Exception> denied=new java.util.concurrent.CompletableFuture<>();
        storage.scanHistory("peer",null,true,()->false,(id,message)->{
            throw new AssertionError("Private message in public scan");
        },()->denied.completeExceptionally(new AssertionError("Private scan accepted")),denied::complete);
        assertTrue(denied.get(10,java.util.concurrent.TimeUnit.SECONDS).getMessage().contains("Public history"));
    }

    @Test public void windowCursorsRecoverBothEdgesWithoutDuplicatingBoundary() throws Exception {
        long now=System.currentTimeMillis();
        for(int i=0;i<30;i++)storage.addMessage("#room",new MessageInfo(null,new Date(now),"row"+i,
                MessageInfo.MessageType.NORMAL),null,null).get();
        io.mrarm.chatlib.dto.MessageList all=storage.getMessages("#room",30,null,null,null,null).get();
        io.mrarm.chatlib.dto.MessageId first=all.getMessageIds().get(10),last=all.getMessageIds().get(19);
        io.mrarm.chatlib.dto.MessageList older=storage.getMessages("#room",10,null,
                SQLiteMessageStorageApi.historyCursor(first,false),null,null).get();
        io.mrarm.chatlib.dto.MessageList newer=storage.getMessages("#room",10,null,
                SQLiteMessageStorageApi.historyCursor(last,true),null,null).get();
        assertEquals(all.getMessageIds().subList(0,10),older.getMessageIds());
        assertEquals(all.getMessageIds().subList(20,30),newer.getMessageIds());
        assertEquals("row9",older.getMessages().get(9).getMessage());
        assertEquals("row20",newer.getMessages().get(0).getMessage());
    }

    @Test public void compactSearchIdReadsExactRowAndRejectsChangedPrivateOwner() throws Exception {
        java.util.concurrent.atomic.AtomicReference<PrivateHistoryScope> owner=
                new java.util.concurrent.atomic.AtomicReference<>(new PrivateHistoryScope("owner-a"));
        storage.setPrivateHistoryRouter((nick,message)->owner::get);
        storage.addMessage("peer",new MessageInfo(null,new Date(),"a",MessageInfo.MessageType.NORMAL),null,null).get();
        io.mrarm.chatlib.dto.MessageId id=storage.getMessages("peer",1,null,null,null,null).get().getMessageIds().get(0);
        String key=SQLiteMessageStorageApi.searchViewKey(id);
        assertEquals("a",storage.readSearchResult("peer",id.toString(),key,null,null).get().getMessage());
        owner.set(new PrivateHistoryScope("owner-b"));
        storage.addMessage("peer",new MessageInfo(null,new Date(),"b",MessageInfo.MessageType.NORMAL),null,null).get();
        try {
            storage.getMessages("peer",1,null,SQLiteMessageStorageApi.historyCursor(id,true),null,null).get();
            org.junit.Assert.fail("Changed private cursor accepted");
        } catch(java.util.concurrent.ExecutionException expected) {
            assertTrue(expected.getCause().getMessage().contains("view changed"));
        }
        try {
            storage.readSearchResult("peer",id.toString(),key,null,null).get();
            org.junit.Assert.fail("Changed private view accepted");
        } catch(java.util.concurrent.ExecutionException expected) {
            assertTrue(expected.getCause().getMessage().contains("view changed"));
        }
    }

    @Test public void manualAndInactiveDeletionNeverTouchOtherOwnersOrChannels() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick.startsWith("#")?null:new PrivateHistoryScope(nick));
        long now=System.currentTimeMillis();
        storage.addMessage("old",new MessageInfo(null,new Date(now-40L*86400000),"old",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("old",new MessageInfo(null,new Date(now),"quit",MessageInfo.MessageType.PRIVATE_PRESENCE_OFFLINE),null,null).get();
        storage.addMessage("protected",new MessageInfo(null,new Date(now-40L*86400000),"kept",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("recent",new MessageInfo(null,new Date(now),"recent",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("#channel",new MessageInfo(null,new Date(now),"channel",MessageInfo.MessageType.NORMAL),null,null).get();
        assertEquals(3,storage.listPrivateHistories().get().size());
        assertEquals(1,storage.listPrivateHistories().get().get("old").messages);
        assertEquals(Integer.valueOf(1),storage.deletePrivateHistories(java.util.Collections.emptySet(),
                now-30L*86400000,java.util.Collections.singleton("protected")).get());
        assertTrue(storage.getMessages("old",10,null,null,null,null).get().getMessages().isEmpty());
        assertEquals(2,storage.listPrivateHistories().get().size());
        assertEquals(Integer.valueOf(1),storage.deletePrivateHistories(java.util.Collections.singleton("protected"),
                0,java.util.Collections.singleton("protected")).get());
        assertEquals("recent",storage.getMessages("recent",10,null,null,null,null).get().getMessages().get(0).getMessage());
        assertEquals("channel",storage.getMessages("#channel",10,null,null,null,null).get().getMessages().get(0).getMessage());
    }

    @Test public void manualDeletionTouchesOnlySelectedDaysIncludingOrphanPeerMetadata() throws Exception {
        java.text.SimpleDateFormat format=new java.text.SimpleDateFormat(
                "'messages-'yyyy-MM-dd'.db'",java.util.Locale.getDefault());
        java.util.Calendar date=java.util.Calendar.getInstance();
        File orphanDay=null;
        for(int day=1;day<=8;day++) {
            date.add(java.util.Calendar.DAY_OF_MONTH,-1);
            File path=new File(directory,format.format(date.getTime()));
            DailyHistoryFixture daily=new DailyHistoryFixture(storage,day,path,false);
            try {
                daily.addMessage("#keep",new MessageInfo(null,date.getTime(),"channel",MessageInfo.MessageType.NORMAL));
                if(day==1)daily.addMessage("Nick",new MessageInfo(null,date.getTime(),"selected",
                        MessageInfo.MessageType.NORMAL),new PrivateHistoryScope("selected"));
                daily.addMessage("Other",new MessageInfo(null,date.getTime(),"protected",
                        MessageInfo.MessageType.NORMAL),new PrivateHistoryScope("other"));
            } finally {daily.close(false);}
            DailyHistoryFixture.exportV4(path);
            if(day==2) {
                orphanDay=path;
                try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                        path.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                    db.execSQL("INSERT INTO tiarca_private_peers(owner,nick,at) VALUES(?,?,?)",
                            new Object[]{"selected","oldNickname",date.getTimeInMillis()});
                }
            }
        }
        storage.open();
        java.util.Set<String> retained=new java.util.HashSet<>();
        storage.setPrivateHistoryListeners(null,owners->{retained.clear();retained.addAll(owners);});
        long before=storage.databaseOpenCount();
        assertEquals(Integer.valueOf(1),storage.deletePrivateHistories(java.util.Collections.singleton("selected"),
                0,java.util.Collections.singleton("other")).get());
        // Migration and all inventory operations share one database.
        assertEquals(1L,storage.databaseOpenCount()-before);
        assertTrue(!orphanDay.exists());
        assertEquals(java.util.Collections.singleton("other"),retained);
        assertEquals(8L,storage.listPrivateHistories().get().get("other").messages);
        assertEquals(8L,storage.listChannelHistories().get().get("#keep").messages);
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                new File(directory,SQLiteMessageStorageFile.FILE_NAME).getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT DISTINCT owner FROM tiarca_private_peers ORDER BY owner",null)) {
            assertTrue(c.moveToFirst());
            assertEquals("other",c.getString(0));
            assertTrue(!c.moveToNext());
        }
    }

    @Test public void batchedPrivateRemovalPreservesHighWaterIdAcrossMultipleBatches() {
        java.util.Set<String> selected=new java.util.LinkedHashSet<>();
        PrivateHistoryScope keep=new PrivateHistoryScope("keep");
        MessageInfo message=new MessageInfo(null,new Date(),"message",MessageInfo.MessageType.NORMAL);
        file.addMessage("Other",message,keep);
        long high=0;
        for(int i=0;i<251;i++) {
            String owner="owner"+i;
            selected.add(owner);
            high=file.addMessage("Nick",message,new PrivateHistoryScope(owner));
        }
        file.deletePrivateOwners(selected);
        assertEquals(1,file.privateHistoryEntries().size());
        assertEquals("keep",file.privateHistoryEntries().get(0).owner);
        assertEquals(java.util.Collections.singletonList("keep"),file.privatePeerOwners());
        assertTrue(file.addMessage("Other",message,keep)>high);
    }

    @Test public void expiryRemovesOnlyOldMessagesAndPreservesProtectedHistories() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick.startsWith("#")?null:new PrivateHistoryScope(nick));
        long now=System.currentTimeMillis(),old=now-40L*86400000L,cutoff=now-30L*86400000L;
        for(String target:new String[]{"#active","#protected","private","protectedPeer","linkedPeer"}) {
            storage.addMessage(target,new MessageInfo(null,new Date(old),"old",MessageInfo.MessageType.NORMAL),null,null).get();
            storage.addMessage(target,new MessageInfo(null,new Date(now),"new",MessageInfo.MessageType.NORMAL),null,null).get();
        }
        java.util.function.Function<java.util.Map<String,PrivateHistoryEntry>,java.util.List<java.util.Set<String>>> groups=entries->{
            java.util.List<java.util.Set<String>> result=new java.util.ArrayList<>();
            result.add(new java.util.HashSet<>(java.util.Arrays.asList("protectedPeer","linkedPeer")));
            result.add(java.util.Collections.singleton("private"));return result;
        };
        assertEquals(Integer.valueOf(2),storage.expireHistoryMessages(cutoff,cutoff,
                ()->java.util.Collections.singleton("#protected"),
                ()->java.util.Collections.singleton("protectedPeer"),groups).get());
        assertEquals(1,storage.getMessages("#active",10,null,null,null,null).get().getMessages().size());
        assertEquals(2,storage.getMessages("#protected",10,null,null,null,null).get().getMessages().size());
        assertEquals(1,storage.getMessages("private",10,null,null,null,null).get().getMessages().size());
        assertEquals(2,storage.getMessages("linkedPeer",10,null,null,null,null).get().getMessages().size());
    }

    @Test public void combinedMaintenanceReusesDatabaseAndPreservesProtectedGroups() throws Exception {
        storage.setPrivateHistoryRouter((nick,message)->()->nick.startsWith("#")?null:new PrivateHistoryScope(nick));
        long now=System.currentTimeMillis(),old=now-40L*86400000L;
        for(String target:new String[]{"#old","#protected","oldPeer","protectedPeer","linkedPeer"}) {
            storage.addMessage(target,new MessageInfo(null,new Date(old),"old",MessageInfo.MessageType.NORMAL),null,null).get();
        }
        storage.addMessage("#active",new MessageInfo(null,new Date(now),"new",MessageInfo.MessageType.NORMAL),null,null).get();
        java.util.function.Function<java.util.Map<String,PrivateHistoryEntry>,java.util.List<java.util.Set<String>>> groups=
                entries->{
                    java.util.List<java.util.Set<String>> result=new java.util.ArrayList<>();
                    java.util.Set<String> linked=new java.util.HashSet<>(java.util.Arrays.asList("protectedPeer","linkedPeer"));
                    linked.retainAll(entries.keySet());
                    if(!linked.isEmpty())result.add(linked);
                    for(String owner:entries.keySet())if(!linked.contains(owner))result.add(java.util.Collections.singleton(owner));
                    return result;
                };
        // All maintenance reuses the already open database.
        long before=storage.databaseOpenCount();
        storage.listPrivateHistories().get();
        storage.listChannelHistories().get();
        storage.pruneEmptyDailyFiles().get();
        assertEquals(0L,storage.databaseOpenCount()-before);
        before=storage.databaseOpenCount();
        assertEquals(Integer.valueOf(0),storage.maintainHistories(0,0,
                java.util.Collections::emptySet,java.util.Collections::emptySet,groups).get());
        assertEquals(0L,storage.databaseOpenCount()-before);
        before=storage.databaseOpenCount();
        assertEquals(Integer.valueOf(2),storage.maintainHistories(now-30L*86400000L,now-30L*86400000L,
                ()->java.util.Collections.singleton("#protected"),()->java.util.Collections.singleton("protectedPeer"),groups).get());
        assertEquals(0L,storage.databaseOpenCount()-before);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("#protected","#active")),
                storage.listChannelHistories().get().keySet());
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("protectedPeer","linkedPeer")),
                storage.listPrivateHistories().get().keySet());
    }

    @Test public void newlyDiscoveredDailyDatabaseIsImportedOnReopen() throws Exception {
        assertTrue(storage.listChannelHistories().get().isEmpty());
        storage.close();
        File late=new File(directory,"messages-2026-01-02.db");
        DailyHistoryFixture writer=new DailyHistoryFixture(storage,2L,late,false);
        writer.addMessage("#room",new MessageInfo(null,new Date(),"arrived",MessageInfo.MessageType.NORMAL));
        writer.close(false);
        DailyHistoryFixture.exportV4(late);
        storage.open();
        assertEquals("arrived",storage.getMessages("#room",10,null,null,null,null).get().getMessages().get(0).getMessage());
        assertTrue(!late.exists());
    }

    @Test public void unknownLegacyTableRollsBackImportAndRetainsSource() throws Exception {
        File source=new File(directory,"legacy.db");
        DailyHistoryFixture writer=new DailyHistoryFixture(storage,3L,source,false);
        writer.addMessage("#room",new MessageInfo(null,new Date(),"retained",MessageInfo.MessageType.NORMAL));
        writer.close(false);
        DailyHistoryFixture.exportV4(source);
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                source.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)){
            db.execSQL("CREATE TABLE unknown_data(value TEXT)");
        }
        try {
            file.store.importDaily(source,1L);
            org.junit.Assert.fail("Unknown data must not be discarded");
        } catch(IllegalStateException expected) {}
        assertTrue(source.exists());
        file.store.inventory(false,slice->org.junit.Assert.fail("Partial migration committed"));
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                source.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)){
            db.execSQL("DROP TABLE unknown_data");
        }
        assertEquals(0,file.store.importDaily(source,1L));
        assertTrue(!source.exists());
        assertEquals(java.util.Collections.singletonList("retained"),messages("#room"));
    }

    @Test public void committedImportDoesNotDuplicateRowsOnRetry() throws Exception {
        File source=new File(directory,"legacy.db"),copy=new File(directory,"legacy-copy.db");
        DailyHistoryFixture writer=new DailyHistoryFixture(storage,3L,source,false);
        writer.addMessage("#room",new MessageInfo(null,new Date(),"retained",MessageInfo.MessageType.NORMAL));
        writer.close(false);
        DailyHistoryFixture.exportV4(source);
        long modified=source.lastModified();
        java.nio.file.Files.copy(source.toPath(),copy.toPath());
        assertEquals(0,file.store.importDaily(source,1L));
        assertTrue(copy.renameTo(source));
        assertTrue(source.setLastModified(modified));
        file.close(false);
        assertEquals(0,file.store.importDaily(source,1L));
        assertTrue(!source.exists());
        assertEquals(java.util.Collections.singletonList("retained"),messages("#room"));
    }

    private int unifiedFileCount(){
        File[] files=directory.listFiles((dir,name)->name.matches("messages-(history|[0-9]{4}-[0-9]{2}-[0-9]{2})\\.db"));
        return files==null?0:files.length;
    }

    private static void moveToYesterday(File path,java.util.Calendar yesterday){
        long day=yesterday.get(java.util.Calendar.DATE)+yesterday.get(java.util.Calendar.MONTH)*32L+
                yesterday.get(java.util.Calendar.YEAR)*384L;
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                path.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)){
            db.execSQL("UPDATE tiarca_history SET day=?",new Object[]{day});
            db.execSQL("UPDATE tiarca_private_peers SET day=?",new Object[]{day});
        }
    }

    @Test public void unsubscribingLastListenerReleasesChannelEntry() throws Exception {
        io.mrarm.chatlib.message.MessageListener listener =
                (io.mrarm.chatlib.message.MessageListener) java.lang.reflect.Proxy.newProxyInstance(
                        io.mrarm.chatlib.message.MessageListener.class.getClassLoader(),
                        new Class<?>[]{io.mrarm.chatlib.message.MessageListener.class},
                        (proxy, method, args) -> {
                            if ("equals".equals(method.getName())) return proxy == args[0];
                            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                            return null;
                        });
        storage.subscribeChannelMessages("#room", listener, null, null).get();
        storage.unsubscribeChannelMessages("#room", listener, null, null).get();
        java.util.Map<?,?> subscriptions = org.robolectric.util.ReflectionHelpers.getField(storage, "listeners");
        assertTrue(subscriptions.isEmpty());
    }

    @Test public void inventoryUsesOneDatabaseAfterDailyMigration() throws Exception {
        java.text.SimpleDateFormat format=new java.text.SimpleDateFormat(
                "'messages-'yyyy-MM-dd'.db'",java.util.Locale.getDefault());
        java.util.Calendar date=java.util.Calendar.getInstance();
        for(int day=1;day<=8;day++) {
            date.add(java.util.Calendar.DAY_OF_MONTH,-1);
            DailyHistoryFixture daily=new DailyHistoryFixture(storage,day,
                    new File(directory,format.format(date.getTime())),false);
            try {
                daily.addMessage("#room",new MessageInfo(null,date.getTime(),"message",MessageInfo.MessageType.NORMAL));
            } finally {daily.close(false);}
            DailyHistoryFixture.exportV4(new File(directory,format.format(date.getTime())));
        }
        storage.open();
        long before=storage.databaseOpenCount();
        assertEquals(8L,storage.listChannelHistories().get().get("#room").messages);
        assertEquals(1L,storage.databaseOpenCount()-before);
        assertEquals(1,unifiedFileCount());
        assertEquals(8L,storage.listChannelHistories().get().get("#room").messages);
    }
}
