package io.mrarm.chatlib.irc;

import org.junit.Test;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.cap.MessageTagsCapability;
import io.mrarm.chatlib.message.SimpleMessageStorageApi;
import io.mrarm.chatlib.user.SimpleUserInfoApi;

import static org.junit.Assert.*;

public class ReplyMessageTagsTest {
    @Test public void rawRepliesKeepServerIdsAndFallbackText() throws Exception {
        ServerConnectionData connection = new ServerConnectionData();
        connection.setUserInfoApi(new SimpleUserInfoApi());
        SimpleMessageStorageApi storage = new SimpleMessageStorageApi();
        connection.setMessageStorageApi(storage);
        connection.setUserNick("self");
        connection.onChannelJoined("Mario");
        assertNotNull(connection.getCapabilityManager().getCapability(MessageTagsCapability.class));
        MessageHandler handler = new MessageHandler(connection);
        handler.handleLine("@msgid=846~1795987106~1154792 :self!u@host PRIVMSG Mario :hello");
        handler.handleLine("@msgid=next;+reply=846~1795987106~1154792 :self!u@host PRIVMSG Mario :Mario: answer");
        handler.handleLine(":self!u@host PRIVMSG Mario :ordinary");
        java.util.List<MessageInfo> messages = storage.getMessages("Mario", 10,
                new MessageFilterOptions(), null, null, null).get().getMessages();
        assertEquals(3, messages.size());
        for (MessageInfo message : messages) {
            switch (message.getMessage()) {
                case "hello":
                    assertEquals("846~1795987106~1154792", message.getIrcMessageId());
                    assertNull(message.getReplyToIrcMessageId());
                    break;
                case "Mario: answer":
                    assertEquals("next", message.getIrcMessageId());
                    assertEquals("846~1795987106~1154792", message.getReplyToIrcMessageId());
                    break;
                case "ordinary":
                    assertNull(message.getIrcMessageId());
                    assertNull(message.getReplyToIrcMessageId());
                    break;
                default:
                    fail("Unexpected message: " + message.getMessage());
            }
        }
    }
}
