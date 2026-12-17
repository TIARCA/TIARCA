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
    public void renameIncludesDayFirstOpenedForReading() throws Exception {
        assertTrue(storage.getMessages("OldNick", 100, null, null, null, null)
                .get().getMessages().isEmpty());
        storage.addMessage("OldNick", new MessageInfo(null, new Date(), "private history",
                MessageInfo.MessageType.NORMAL), null, null).get();

        storage.renameChannel("OldNick", "NewNick", null, null).get();

        List<MessageInfo> history = storage.getMessages("NewNick", 100, null, null, null, null)
                .get().getMessages();
        assertEquals(1, history.size());
        assertEquals("private history", history.get(0).getMessage());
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
}
