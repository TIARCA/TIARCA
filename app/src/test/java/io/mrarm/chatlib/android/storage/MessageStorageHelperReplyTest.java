package io.mrarm.chatlib.android.storage;

import java.util.Date;
import org.junit.Test;
import io.mrarm.chatlib.dto.MessageInfo;
import static org.junit.Assert.*;

public class MessageStorageHelperReplyTest {
    @Test public void roundTripPreservesIdsAndText() {
        MessageInfo.Builder builder = new MessageInfo.Builder(null, "Mario: answer",
                MessageInfo.MessageType.NORMAL);
        builder.setIrcMessageId("server~123");
        builder.setReplyToIrcMessageId("original~456");
        builder.setStatusMessage(true);
        MessageInfo message = builder.build();
        MessageInfo restored = MessageStorageHelper.deserializeMessage(null, new Date(),
                message.getMessage(), message.getType().asInt(),
                MessageStorageHelper.serializeExtraData(message));
        assertEquals("server~123", restored.getIrcMessageId());
        assertEquals("original~456", restored.getReplyToIrcMessageId());
        assertEquals("Mario: answer", restored.getMessage());
        assertTrue(restored.isStatusMessage());
    }

    @Test public void legacyAndEmptyMetadataRemainUnlinked() {
        for (String extra : new String[]{null, "{}", "{\"ircMessageId\":null,\"replyToIrcMessageId\":\"\"}",
                "{\"ircMessageId\":123,\"replyToIrcMessageId\":{}}"}) {
            MessageInfo restored = MessageStorageHelper.deserializeMessage(null, new Date(),
                    "ordinary", MessageInfo.MessageType.NORMAL.asInt(), extra);
            assertNull(restored.getIrcMessageId());
            assertNull(restored.getReplyToIrcMessageId());
        }
    }
}
