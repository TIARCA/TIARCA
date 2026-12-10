package io.mrarm.irc.chat;

import org.junit.Test;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import static org.junit.Assert.*;

public class ReplyInteractionTest {
    private MessageInfo message(MessageInfo.MessageType type, String id, boolean status) {
        MessageInfo.Builder builder = new MessageInfo.Builder(
                new MessageSenderInfo("Mario", null, null, null, null), "hello", type);
        builder.setIrcMessageId(id);
        builder.setStatusMessage(status);
        return builder.build();
    }

    @Test public void onlyIdentifiableOrdinaryMessagesCanBeRepliedTo() {
        assertTrue(ReplyTarget.isEligible(message(MessageInfo.MessageType.NORMAL, "id", false)));
        assertTrue(ReplyTarget.isEligible(message(MessageInfo.MessageType.ME, "id", false)));
        assertFalse(ReplyTarget.isEligible(message(MessageInfo.MessageType.NORMAL, null, false)));
        assertFalse(ReplyTarget.isEligible(message(MessageInfo.MessageType.NORMAL, "id", true)));
        assertFalse(ReplyTarget.isEligible(message(MessageInfo.MessageType.JOIN, "id", false)));
        assertFalse(ReplyTarget.isEligible(null));
    }

    @Test public void rightSwipeRejectsLeftVerticalAndIncompleteDrags() {
        assertTrue(ReplySwipeTouchListener.rightIntent(50, 10, 40));
        assertFalse(ReplySwipeTouchListener.rightIntent(-50, 0, 40));
        assertFalse(ReplySwipeTouchListener.rightIntent(50, 45, 40));
        assertFalse(ReplySwipeTouchListener.rightIntent(30, 0, 40));
    }
    @Test public void bodyGestureRecognizesBothDirectionsWithoutReversingMidGesture() {
        assertTrue(ReplySwipeTouchListener.directionalIntent(-50, 10, 40, false));
        assertTrue(ReplySwipeTouchListener.directionalIntent(50, 10, 40, true));
        assertFalse(ReplySwipeTouchListener.directionalIntent(50, 10, 40, false));
        assertFalse(ReplySwipeTouchListener.directionalIntent(-50, 45, 40, false));
        assertFalse(ReplySwipeTouchListener.directionalIntent(-30, 0, 40, false));
    }
}
