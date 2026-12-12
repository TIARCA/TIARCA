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
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SQLitePrivateHistoryTest {

    private SQLiteMessageStorageApi storage;
    private SQLiteMessageStorageFile file;
    private File directory;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        directory = new File(context.getCacheDir(), "nick-history-" + UUID.randomUUID());
        assertTrue(directory.mkdirs());
        storage = new SQLiteMessageStorageApi(directory);
        file = new SQLiteMessageStorageFile(storage, 1L,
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
    @Test public void legacyPrivateUpgradePreservesChannelsAndNewHistory() {
        add("Marylean","old private");
        add("Marylean_away","old alias");
        add("NickServ","old service");
        add("#amicizia","channel");
        add("&local","local channel");
        add("+modeless","modeless channel");
        add("!safe","safe channel");
        add("~custom","custom channel");
        add("@#amicizia","status channel");
        add("x-custom","custom letter prefix");
        add("ambiguous:name","unclassified target");
        PrivateHistoryScope owner=new PrivateHistoryScope("account/1");
        file.addMessage("Marylean",new MessageInfo(null,new Date(),"new private",MessageInfo.MessageType.NORMAL),owner);
        file.close(false);
        File dbFile=new File(directory,"messages-test.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.setVersion(1);
        }
        file=new SQLiteMessageStorageFile(storage,1L,dbFile,true);
        assertEquals(3,file.purgeLegacyPrivateTables("#~x"));
        assertEquals(0,file.purgeLegacyPrivateTables("#~x"));
        assertEquals(java.util.Collections.singletonList("channel"),messages("#amicizia"));
        assertEquals(java.util.Collections.singletonList("local channel"),messages("&local"));
        assertEquals(java.util.Collections.singletonList("modeless channel"),messages("+modeless"));
        assertEquals(java.util.Collections.singletonList("safe channel"),messages("!safe"));
        assertEquals(java.util.Collections.singletonList("custom channel"),messages("~custom"));
        assertEquals(java.util.Collections.singletonList("status channel"),messages("@#amicizia"));
        assertEquals(java.util.Collections.singletonList("custom letter prefix"),messages("x-custom"));
        assertEquals(java.util.Collections.singletonList("unclassified target"),messages("ambiguous:name"));
        assertEquals("new private",file.getMessages("Marylean",-1,0,10,false,null,owner).getMessages().get(0).getMessage());
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor c=db.rawQuery("SELECT count(*) FROM sqlite_master WHERE name IN ('messages_Marylean','messages_Marylean_away','messages_NickServ')",null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0,c.getInt(0));
        }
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
}
