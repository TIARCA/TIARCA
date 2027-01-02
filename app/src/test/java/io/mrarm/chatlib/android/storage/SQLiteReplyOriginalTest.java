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

    @Test public void replyFindsOriginalBeyondSevenRetainedDailyFiles() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        File dir=new File(context.getCacheDir(),"reply-days-"+UUID.randomUUID());
        assertTrue(dir.mkdirs());
        SQLiteMessageStorageApi storage=new SQLiteMessageStorageApi(dir);
        int replyId=0;
        try {
            for(int day=1;day<=10;day++) {
                long dateId=2026L*32*12+day;
                DailyHistoryFixture file=new DailyHistoryFixture(storage,dateId,
                        new File(dir,String.format(java.util.Locale.ROOT,"messages-2026-01-%02d.db",day)),false);
                try {
                    if(day==1)file.addMessage("#room",message("original","ten days earlier",false));
                    else if(day==10)replyId=(int)file.addMessage("#room",message("reply","reply",false));
                    else file.addMessage("#room",message("other"+day,"other",false));
                } finally {file.close(false);}
                DailyHistoryFixture.exportV4(new File(dir,String.format(java.util.Locale.ROOT,"messages-2026-01-%02d.db",day)));
            }
            storage.open();
            SQLiteMessageStorageApi.ReplyOriginal result=storage.findReplyOriginal("#room",
                    new SQLiteMessageStorageApi.MyMessageId(2026L*32*12+10,replyId),"original",
                    false,null,null).get();
            assertNotNull(result);
            assertEquals("ten days earlier",result.message.getMessage());
        } finally {
            storage.dispose();
            File[] files=dir.listFiles();
            if(files!=null)for(File file:files)file.delete();
            dir.delete();
        }
    }

    @Test public void exactMatchIsConversationScopedAndBeforeReply() {
        Context context = ApplicationProvider.getApplicationContext();
        File dir = new File(context.getCacheDir(), "reply-history-" + UUID.randomUUID());
        assertTrue(dir.mkdirs());
        SQLiteMessageStorageApi storage = new SQLiteMessageStorageApi(dir);
        DailyHistoryFixture file = new DailyHistoryFixture(storage, 1L,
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
