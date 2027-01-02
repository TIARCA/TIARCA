package io.mrarm.chatlib.irc;

import org.junit.Test;
import org.junit.After;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageInfo;
import static org.junit.Assert.*;

public class IRCReplySendingTest {
    private IRCConnection live;
    private Socket peer;
    private BufferedReader wire;

    private IRCConnection connection() throws Exception {
        live=new IRCConnection();
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
            server.setSoTimeout(5000);
            IRCConnectionRequest request=new IRCConnectionRequest()
                    .setServerAddress(server.getInetAddress().getHostAddress(),server.getLocalPort())
                    .addNick("self").setUser("self").setRealName("test");
            java.util.concurrent.Future<Void> registered=live.connect(request,null,null);
            peer=server.accept();
            peer.setSoTimeout(5000);
            wire=new BufferedReader(new InputStreamReader(peer.getInputStream(),StandardCharsets.UTF_8));
            assertEquals("CAP LS 302",wire.readLine());
            assertEquals("NICK self",wire.readLine());
            assertEquals("USER self 0 * :test",wire.readLine());
            peer.getOutputStream().write((":irc.test CAP * LS :unknown-capability\r\n"+
                    ":irc.test 001 self :Welcome\r\n:irc.test 422 self :No MOTD\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            assertEquals("CAP END",wire.readLine().trim());
            registered.get(5,TimeUnit.SECONDS);
        }
        live.getServerConnectionData().onChannelJoined("Mario");
        return live;
    }

    @After public void close() throws Exception {
        if(live!=null)live.dispose();
        if(peer!=null)peer.close();
    }

    private String readWire() throws IOException {return wire.readLine()+"\r\n";}

    private List<MessageInfo> messages(IRCConnection connection) throws Exception {
        return connection.getMessageStorageApi().getMessages("Mario", 20,
                new MessageFilterOptions(), null, null, null).get().getMessages();
    }

    @Test public void taggedReplyUsesServerEchoExactlyOnce() throws Exception {
        IRCConnection connection = connection();
        connection.getServerConnectionData().getCapabilityManager().onCapabilitiesAck(
                Arrays.asList("message-tags", "echo-message"));
        connection.sendReply("Mario", "Mario", "original~123", "ciao", null, null).get();
        assertEquals("@+reply=original~123 PRIVMSG Mario :Mario: ciao\r\n", readWire());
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
        IRCConnection connection = connection();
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
        IRCConnection connection = connection();
        connection.getServerConnectionData().getCapabilityManager().onCapabilitiesAck(
                Collections.singletonList("message-tags"));
        connection.sendReply("Mario", "Mario", "original", "first", null, null).get();
        assertEquals("@+reply=original PRIVMSG Mario :Mario: first\r\n", readWire());
        assertEquals("original", messages(connection).get(0).getReplyToIrcMessageId());

        connection.getServerConnectionData().getCapabilityManager().onServerCapabilitiesRemoved(
                Collections.singletonList("message-tags"));
        connection.sendReply("Mario", "Mario", "original", "second", null, null).get();
        assertEquals("PRIVMSG Mario :Mario: second\r\n", readWire());
        assertEquals(2, messages(connection).size());
        for (MessageInfo message : messages(connection))
            if ("Mario: second".equals(message.getMessage()))
                assertNull(message.getReplyToIrcMessageId());
    }

    @Test public void incrementalAckAndRemovalPreserveOtherCapabilities() throws Exception {
        IRCConnection connection = connection();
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
        char[] large = new char[9000];
        Arrays.fill(large, 'x');
        char[] tag = new char[2000];
        Arrays.fill(tag, 'a');
        String valid = "@test=" + new String(tag) + " :self!u@host PRIVMSG Mario :ciao";
        String input = new String(large) + "\r\n" + valid + "\r\nPING :next\r\n";
        ByteArrayInputStream stream=new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
        byte[] buffer=new byte[8191+512];
        assertEquals(valid,IrcTransport.readLine(stream,buffer,StandardCharsets.UTF_8));
        assertEquals("PING :next",IrcTransport.readLine(stream,buffer,StandardCharsets.UTF_8));
    }
}
