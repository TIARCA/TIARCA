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

    @Test public void displayIdentityRoundTripsWithoutGrantingLiveAuthority() {
        io.mrarm.chatlib.dto.MessageSenderInfo sender=new io.mrarm.chatlib.dto.MessageSenderInfo(
                "Nick","ident","host",null,null,false,true,false,null);
        MessageInfo original=new MessageInfo(sender,new Date(),"hello",MessageInfo.MessageType.NORMAL);
        original.setColorIdentityId(1246L);
        MessageInfo restored=MessageStorageHelper.deserializeMessage(
                MessageStorageHelper.deserializeSenderInfo(MessageStorageHelper.serializeSenderInfo(sender),null),
                original.getDate(),original.getMessage(),original.getType().asInt(),
                MessageStorageHelper.serializeExtraData(original));
        assertEquals(1246L,restored.getColorIdentityId());
        assertFalse(restored.getSender().hasLiveIdentityObservation());
        assertNull(restored.getSender().getObservedAccount());
        assertEquals(0,MessageStorageHelper.deserializeMessage(sender,new Date(),"old",0,"{}").getColorIdentityId());
        assertEquals(0,MessageStorageHelper.deserializeMessage(sender,new Date(),"old",0,
                "{\"colorId\":-1}").getColorIdentityId());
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

    @Test public void historicalAccountSurvivesReloadWithoutLiveAuthority() {
        for(String account:new String[]{"account","*",null}) {
            io.mrarm.chatlib.dto.MessageSenderInfo sender=new io.mrarm.chatlib.dto.MessageSenderInfo(
                    "Nick","ident","host",null,null,false,true,true,account);
            MessageInfo original=new MessageInfo(sender,new Date(),"hello",MessageInfo.MessageType.NORMAL);
            MessageInfo restored=MessageStorageHelper.deserializeMessage(
                    MessageStorageHelper.deserializeSenderInfo(MessageStorageHelper.serializeSenderInfo(sender),null),
                    original.getDate(),original.getMessage(),original.getType().asInt(),
                    MessageStorageHelper.serializeExtraData(original));
            assertEquals(account,restored.getSender().getObservedAccount());
            assertFalse(restored.getSender().hasLiveIdentityObservation());
            assertFalse(restored.getSender().wasLiveChannelMember());
        }
    }

    @Test public void outgoingMetadataSurvivesHistoryReload() {
        MessageInfo original = new MessageInfo(null, new Date(), "hello", MessageInfo.MessageType.NORMAL)
                .withDelivery(MessageInfo.DeliveryState.FAILED, "local-id", "716");
        MessageInfo restored = MessageStorageHelper.deserializeMessage(null, original.getDate(),
                original.getMessage(), original.getType().asInt(), MessageStorageHelper.serializeExtraData(original));
        assertEquals(MessageInfo.DeliveryState.FAILED, restored.getDeliveryState());
        assertEquals("local-id", restored.getOutgoingId());
        assertEquals("716", restored.getDeliveryError());
    }
}
