package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageInfo;
import static org.junit.Assert.*;

public class IRCReplySendingTest {
    private static void setField(IRCConnection connection, String name, Object value) throws Exception {
        Field field = IRCConnection.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(connection, value);
    }

    private IRCConnection connection(ByteArrayOutputStream output) throws Exception {
        IRCConnection connection = new IRCConnection();
        setField(connection, "charset", StandardCharsets.UTF_8);
        setField(connection, "socketOutputStream", output);
        connection.getServerConnectionData().setUserNick("self");
        connection.getServerConnectionData().onChannelJoined("Mario");
        return connection;
    }

    private List<MessageInfo> messages(IRCConnection connection) throws Exception {
        return connection.getMessageStorageApi().getMessages("Mario", 20,
                new MessageFilterOptions(), null, null, null).get().getMessages();
    }

    @Test public void taggedReplyUsesServerEchoExactlyOnce() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        IRCConnection connection = connection(output);
        connection.getServerConnectionData().getCapabilityManager().onCapabilitiesAck(
                Arrays.asList("message-tags", "echo-message"));
        output.reset();
        connection.sendReply("Mario", "Mario", "original~123", "ciao", null, null).get();
        assertEquals("@+reply=original~123 PRIVMSG Mario :Mario: ciao\r\n", output.toString("UTF-8"));
        assertEquals(1, messages(connection).size());
        assertEquals(MessageInfo.DeliveryState.PENDING, messages(connection).get(0).getDeliveryState());
        assertNull(messages(connection).get(0).getIrcMessageId());
        String localId = messages(connection).get(0).getOutgoingId();
        assertNotNull(localId);

        new MessageHandler(connection.getServerConnectionData()).handleLine(
                "@msgid=own~456;+reply=original~123 :self!u@host PRIVMSG Mario :Mario: ciao");
        assertEquals(1, messages(connection).size());
        assertEquals(MessageInfo.DeliveryState.CONFIRMED, messages(connection).get(0).getDeliveryState());
        assertEquals(localId, messages(connection).get(0).getOutgoingId());
        assertEquals("own~456", messages(connection).get(0).getIrcMessageId());
        assertEquals("original~123", messages(connection).get(0).getReplyToIrcMessageId());
    }

    @Test public void callerIdRejectionKeepsOutgoingReplyInHistory() throws Exception {
        IRCConnection connection = connection(new ByteArrayOutputStream());
        connection.getServerConnectionData().getCapabilityManager().onCapabilitiesAck(
                Arrays.asList("message-tags", "echo-message"));
        connection.sendReply("Mario", "Mario", "original", "ciao", null, null).get();
        assertEquals(1, messages(connection).size());
        assertEquals(MessageInfo.DeliveryState.PENDING, messages(connection).get(0).getDeliveryState());
        MessageHandler handler = new MessageHandler(connection.getServerConnectionData());
        try {
            handler.handleLine(":irc.example 716 self Mario :is in +g mode");
        } catch (InvalidMessageException ignored) {
            // Chatlib may not register a status handler for this numeric; the tracker
            // still observes the numeric before normal handler dispatch.
        }
        assertEquals(1, messages(connection).size());
        MessageInfo failed = messages(connection).get(0);
        assertEquals(MessageInfo.DeliveryState.FAILED, failed.getDeliveryState());
        assertEquals("716", failed.getDeliveryError());
        assertEquals("original", failed.getReplyToIrcMessageId());
        assertEquals("Mario: ciao", failed.getMessage());
    }

    @Test public void noEchoUsesLocalReplyAndNoTagsUsesPlainFallback() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        IRCConnection connection = connection(output);
        connection.getServerConnectionData().getCapabilityManager().onCapabilitiesAck(
                Collections.singletonList("message-tags"));
        output.reset();
        connection.sendReply("Mario", "Mario", "original", "first", null, null).get();
        assertEquals("@+reply=original PRIVMSG Mario :Mario: first\r\n", output.toString("UTF-8"));
        assertEquals("original", messages(connection).get(0).getReplyToIrcMessageId());

        connection.getServerConnectionData().getCapabilityManager().onServerCapabilitiesRemoved(
                Collections.singletonList("message-tags"));
        output.reset();
        connection.sendReply("Mario", "Mario", "original", "second", null, null).get();
        assertEquals("PRIVMSG Mario :Mario: second\r\n", output.toString("UTF-8"));
        assertEquals(2, messages(connection).size());
        for (MessageInfo message : messages(connection))
            if ("Mario: second".equals(message.getMessage()))
                assertNull(message.getReplyToIrcMessageId());
    }

    @Test public void incrementalAckAndRemovalPreserveOtherCapabilities() throws Exception {
        IRCConnection connection = connection(new ByteArrayOutputStream());
        io.mrarm.chatlib.irc.cap.CapabilityManager manager =
                connection.getServerConnectionData().getCapabilityManager();
        manager.onCapabilitiesAck(Collections.singletonList("message-tags"));
        manager.onCapabilitiesAck(Collections.singletonList("echo-message"));
        assertTrue(manager.isEnabled("message-tags"));
        assertTrue(manager.isEnabled("echo-message"));
        manager.onCapabilitiesAck(Collections.singletonList("-echo-message"));
        assertFalse(manager.isEnabled("echo-message"));
        assertTrue(manager.isEnabled("message-tags"));
        manager.onServerCapabilitiesRemoved(Collections.singletonList("message-tags"));
        assertFalse(manager.isEnabled("message-tags"));
        try {
            connection.getServerConnectionData().getCommandHandlerList().getHandlerFor("TAGMSG");
            fail("Removed capability still handles TAGMSG");
        } catch (InvalidMessageException expected) { }
    }

    @Test public void tagsHaveSeparateByteBudgetAndCannotInjectCommands() throws Exception {
        char[] chars = new char[480];
        Arrays.fill(chars, 'x');
        ReplyWire wire = ReplyWire.create("#room", "Mario", "semi;slash\\", new String(chars),
                true, StandardCharsets.UTF_8);
        assertTrue(new String(wire.bytes, StandardCharsets.UTF_8).startsWith(
                "@+reply=semi\\:slash\\\\ PRIVMSG #room :Mario: "));
        assertTrue(wire.bytes.length > 512);
        for (String body : new String[]{"hello\r\nQUIT", "hello\0", "hello\nMODE", ""}) {
            try {
                ReplyWire.create("#room", "Mario", "id", body, true, StandardCharsets.UTF_8);
                fail("Invalid body accepted");
            } catch (IOException expected) { }
        }
        try {
            ReplyWire.create("#room", "Mario", "id\r\nQUIT", "hello", true, StandardCharsets.UTF_8);
            fail("Invalid ID accepted");
        } catch (IOException expected) { }
    }

    @Test public void readerAcceptsLongTagsAndDrainsOversizedLine() throws Exception {
        IRCConnection connection = connection(new ByteArrayOutputStream());
        char[] large = new char[9000];
        Arrays.fill(large, 'x');
        char[] tag = new char[2000];
        Arrays.fill(tag, 'a');
        String valid = "@test=" + new String(tag) + " :self!u@host PRIVMSG Mario :ciao";
        String input = new String(large) + "\r\n" + valid + "\r\nPING :next\r\n";
        setField(connection, "socketInputStream",
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
        Method read = IRCConnection.class.getDeclaredMethod("readCommand");
        read.setAccessible(true);
        assertEquals(valid, read.invoke(connection));
        assertEquals("PING :next", read.invoke(connection));
    }
}
