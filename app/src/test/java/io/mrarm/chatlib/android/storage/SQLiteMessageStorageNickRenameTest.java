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
public class SQLiteMessageStorageNickRenameTest {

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

    @Test
    public void renameFindsHistoricalNicknameDespiteDifferentCapitalization() {
        add("ReSiLiEnZa", "original history");
        file.renameChannel("resilienza", "RESILIENZA_OUT");

        assertEquals(1, messages("resilienza_out").size());
        assertTrue(messages("RESILIENZA_OUT").contains("original history"));
    }

    @Test
    public void renameMergesExistingDestinationWithoutDuplication() {
        add("Resilienza", "previous message");
        add("resilienza_out", "new message");

        file.renameChannel("RESILIENZA", "RESILIENZA_OUT");
        file.renameChannel("RESILIENZA", "RESILIENZA_OUT");

        List<String> merged = messages("resilienza_out");
        assertEquals(2, merged.size());
        assertTrue(merged.contains("previous message"));
        assertTrue(merged.contains("new message"));
    }

    @Test
    public void incomingMessageBeforeRenameStaysAtEndOfLongHistory() {
        long base = 1_760_000_000_000L;
        for (int i = 0; i < 150; i++)
            addAt("Resilienza", "history " + i, base + i);
        // The incoming message is stored under the new nick while the rename is queued.
        addAt("Resilienza_out", ":*", base + 1_000);

        file.renameChannel("Resilienza", "Resilienza_out");

        List<String> newest = file.getMessages("Resilienza_out", -1, 0, 25, false, null)
                .getMessages().stream().map(MessageInfo::getMessage)
                .collect(Collectors.toList());
        assertEquals(25, newest.size());
        assertEquals(":*", newest.get(newest.size() - 1));
        assertEquals("history 126", newest.get(0));
        assertEquals(100, messages("Resilienza_out").size());
    }

    @Test
    public void mergeOrdersBothHistoriesByTimestampNotInsertionOrder() {
        long base = 1_760_000_000_000L;
        addAt("Resilienza", "newer under old nick", base + 20);
        addAt("Resilienza_out", "older under new nick", base + 10);
        file.renameChannel("Resilienza", "Resilienza_out");
        assertEquals(java.util.Arrays.asList("older under new nick", "newer under old nick"),
                messages("Resilienza_out"));
    }

    @Test
    public void consecutiveNickChangesPreserveHistory() {
        add("Resilienza", "original");
        file.renameChannel("RESILIENZA", "Resilienza_out");
        add("Resilienza_out", "second");
        file.renameChannel("RESILIENZA_OUT", "another_nick");

        List<String> merged = messages("another_nick");
        assertEquals(2, merged.size());
        assertTrue(merged.contains("original"));
        assertTrue(merged.contains("second"));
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
    @Test public void guardedFileRenameNeverMergesSeparateTables() {
        add("OldNick","old");
        add("NewNick","new");
        try {
            file.renameChannelWithoutMerge("OldNick","NewNick");
            org.junit.Assert.fail("Destination must not be overwritten");
        } catch(IllegalStateException expected) {}
        assertEquals(java.util.Collections.singletonList("old"),messages("OldNick"));
        assertEquals(java.util.Collections.singletonList("new"),messages("NewNick"));
    }

    @Test public void serializedUnusedDestinationRenameKeepsRowIds() throws Exception {
        MessageInfo m=new MessageInfo(null,new Date(),"old",MessageInfo.MessageType.NORMAL);
        assertTrue(storage.isPrivateHistoryUnused("OldNick",null,null).get(5,java.util.concurrent.TimeUnit.SECONDS));
        storage.addMessage("OldNick",m,null,null).get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(!storage.isPrivateHistoryUnused("OldNick",null,null).get(5,java.util.concurrent.TimeUnit.SECONDS));
        io.mrarm.chatlib.dto.MessageList before=storage.getMessages("OldNick",10,null,null,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(storage.renameChannelIfUnused("OldNick","NewNick",()->true,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS));
        io.mrarm.chatlib.dto.MessageList after=storage.getMessages("NewNick",10,null,null,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals("old",after.getMessages().get(0).getMessage());
        assertEquals(before.getMessageIds().get(0).toString(),after.getMessageIds().get(0).toString());
        assertTrue(storage.isPrivateHistoryUnused("OldNick",null,null).get(5,java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test public void serializedMoveRefusesExistingDestinationAndRollsBackOnStaleGuard() throws Exception {
        storage.addMessage("OldNick",new MessageInfo(null,new Date(),"old",MessageInfo.MessageType.NORMAL),
                null,null).get(5,java.util.concurrent.TimeUnit.SECONDS);
        storage.addMessage("Taken",new MessageInfo(null,new Date(),"other",MessageInfo.MessageType.NORMAL),
                null,null).get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(!storage.renameChannelIfUnused("OldNick","Taken",()->true,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS));
        java.util.concurrent.atomic.AtomicInteger checks=new java.util.concurrent.atomic.AtomicInteger();
        assertTrue(!storage.renameChannelIfUnused("OldNick","NewNick",()->checks.incrementAndGet()<4,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("old",storage.getMessages("OldNick",10,null,null,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS).getMessages().get(0).getMessage());
        assertEquals("other",storage.getMessages("Taken",10,null,null,null,null)
                .get(5,java.util.concurrent.TimeUnit.SECONDS).getMessages().get(0).getMessage());
        assertTrue(storage.isPrivateHistoryUnused("NewNick",null,null).get(5,java.util.concurrent.TimeUnit.SECONDS));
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
}
