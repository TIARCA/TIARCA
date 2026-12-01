package io.mrarm.irc.dialog;

import org.junit.Test;
import java.util.Arrays;
import java.util.Date;
import io.mrarm.chatlib.dto.ChannelModeMessageInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.TopicWhoTimeMessageInfo;

import static io.mrarm.chatlib.dto.MessageInfo.MessageType.*;
import static org.junit.Assert.*;

public class ChatMessageSearchContentTest {
    private final Date date = new Date(0);
    private MessageSenderInfo sender(String nick) {
        return new MessageSenderInfo(nick, null, null, null, null);
    }

    private boolean matches(MessageInfo message, String query) {
        return ChatMessageSearchContent.matches(ChatMessageSearchContent.nick(message),
                ChatMessageSearchContent.body(message), query);
    }

    @Test public void ordinaryScopeUnchanged() {
        assertEquals(Arrays.asList(NORMAL, NOTICE, ME), ChatMessageSearchContent.types(false));
        assertTrue(ChatMessageSearchContent.types(true).containsAll(Arrays.asList(JOIN, PART,
                QUIT, KICK, MODE, NICK_CHANGE, TOPIC, TOPIC_WHOTIME, PRIVATE_PRESENCE_OFFLINE)));
        assertFalse(ChatMessageSearchContent.types(true).contains(DISCONNECT_WARNING));
        assertTrue(matches(new MessageInfo(sender("Nick"), date, "Hello", NORMAL), "HELLO"));
        assertTrue(matches(new MessageInfo(sender("Nick"), date, "Hello", NORMAL), "nick"));
        assertFalse(ChatMessageSearchContent.isSearchable(new MessageInfo(sender("Nick"), date, null, NORMAL)));
    }

    @Test public void presenceEventsWithoutText() {
        for (MessageInfo.MessageType type : Arrays.asList(JOIN, PART, QUIT, PRIVATE_PRESENCE_OFFLINE)) {
            MessageInfo message = new MessageInfo(sender("Nick"), date, null, type);
            assertTrue(ChatMessageSearchContent.isSearchable(message));
            assertTrue(ChatMessageSearchContent.isPresence(type));
            assertTrue(matches(message, "NICK"));
        }
    }

    @Test public void modeTargetsAndMasks() {
        MessageInfo mode = new ChannelModeMessageInfo(sender("Op"), date, Arrays.asList(
                new ChannelModeMessageInfo.Entry(ChannelModeMessageInfo.EntryType.NICK_FLAG, 'v', "Nick", false),
                new ChannelModeMessageInfo.Entry(ChannelModeMessageInfo.EntryType.NICK_FLAG, 'v', "Other", true),
                new ChannelModeMessageInfo.Entry(ChannelModeMessageInfo.EntryType.LIST, 'b', "Bad!*@*", false)));
        assertTrue(ChatMessageSearchContent.isSearchable(mode));
        assertEquals("MODE +v Nick -v Other +b Bad!*@*", ChatMessageSearchContent.body(mode));
        assertTrue(matches(mode, "nick"));
        assertTrue(matches(mode, "OTHER"));
        assertTrue(matches(mode, "bad"));
        assertTrue(matches(mode, "op"));
        assertFalse(matches(mode, "missing"));
    }

    @Test public void structuredTargetsAndReasons() {
        assertTrue(matches(new KickMessageInfo(sender("Op"), date, "Target", "Spam"), "target"));
        assertTrue(matches(new KickMessageInfo(sender("Op"), date, "Target", "Spam"), "spam"));
        MessageInfo rename = new NickChangeMessageInfo(sender("OldNick"), date, "NewNick");
        assertTrue(matches(rename, "oldnick"));
        assertTrue(matches(rename, "newnick"));
        assertTrue(matches(new TopicWhoTimeMessageInfo(null, date, sender("Setter"), date), "setter"));
        assertTrue(matches(new MessageInfo(null, date, "New topic", TOPIC), "topic"));
    }

    @Test public void highlightingUsesOriginalStringOffsets() {
        assertEquals(2, ChatMessageSearchContent.indexOfIgnoreCase("İ Nick", "nick", 0));
        assertFalse(ChatMessageSearchContent.matches("", "", ""));
    }
}
