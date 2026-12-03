package io.mrarm.chatlib.android.storage;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.UUID;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SQLiteReplyOriginalTest {
    private MessageInfo message(String id, String text, boolean status) {
        MessageInfo.Builder builder = new MessageInfo.Builder(
                new MessageSenderInfo("Mario", null, null, null, null), text,
                MessageInfo.MessageType.NORMAL);
        builder.setIrcMessageId(id);
        builder.setStatusMessage(status);
        return builder.build();
    }

    @Test public void exactMatchIsConversationScopedAndBeforeReply() {
        Context context = ApplicationProvider.getApplicationContext();
        File dir = new File(context.getCacheDir(), "reply-history-" + UUID.randomUUID());
        assertTrue(dir.mkdirs());
        SQLiteMessageStorageApi storage = new SQLiteMessageStorageApi(dir);
        SQLiteMessageStorageFile file = new SQLiteMessageStorageFile(storage, 1L,
                new File(dir, "test.db"), false);
        try {
            long original = file.addMessage("#room", message("id;\\42", "original", false));
            file.addMessage("#room", message("id;\\420", "similar ID", false));
            file.addMessage("#room", message("id;\\42", "ops only", true));
            file.addMessage("#other", message("other-id", "other room", false));
            long reply = file.addMessage("#room", message("reply", "reply", false));
            file.addMessage("#room", message("id;\\42", "later", false));
            SQLiteMessageStorageApi.ReplyOriginal found = file.findReplyOriginal(
                    "#room", (int) reply, "id;\\42", false);
            assertNotNull(found);
            assertEquals("original", found.message.getMessage());
            assertEquals(new SQLiteMessageStorageApi.MyMessageId(1L, (int) original), found.id);
            assertNull(file.findReplyOriginal("#room", (int) reply, "other-id", false));
            assertNull(file.findReplyOriginal("#room", (int) original, "id;\\42", false));
            assertEquals("ops only", file.findReplyOriginal("#room", (int) reply,
                    "id;\\42", true).message.getMessage());
        } finally {
            file.close(false);
            storage.close();
            File[] files = dir.listFiles();
            if (files != null)
                for (File child : files)
                    child.delete();
            dir.delete();
        }
    }
}
