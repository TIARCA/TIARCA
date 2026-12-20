package io.mrarm.chatlib.irc;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.handlers.MessageCommandHandler;
import io.mrarm.chatlib.message.SimpleMessageStorageApi;
import io.mrarm.chatlib.user.SimpleUserInfoApi;

import static org.junit.Assert.assertEquals;

public class PrivateConversationLocalEchoTest {

    @Test
    public void locallyRegisteredPrivateConversationReceivesSelfMessage() throws Exception {
        ServerConnectionData connection = createConnection();
        SimpleMessageStorageApi messages = (SimpleMessageStorageApi) connection.getMessageStorageApi();
        connection.onChannelJoined("Mario");

        handleSelfMessage(connection, "Mario", "Ciao");

        assertMessageStored(messages, "Mario");
    }

    @Test
    public void staleUnregisteredPrivateConversationReceivesSelfMessage() throws Exception {
        ServerConnectionData connection = createConnection();
        SimpleMessageStorageApi messages = (SimpleMessageStorageApi) connection.getMessageStorageApi();

        // A remote NICK change can leave chatlib's private-query map under the old nickname while
        // TIARCA already displays and sends to the new nickname. The outgoing PRIVMSG must still
        // create/use the current target locally so the self message is not lost from the query.
        handleSelfMessage(connection, "Resilienza", "Ciao");

        assertMessageStored(messages, "Resilienza");
    }

    @Test
    public void outgoingPrivateMessageReservesTabBeforeLocalEchoAndResolvesAfter() throws Exception {
        ServerConnectionData connection = createConnection();
        java.util.List<String> order = new java.util.ArrayList<>();
        connection.setPrivateLocalEchoListener(nick -> {
            assertEquals("NewNick",nick);
            org.junit.Assert.assertFalse(connection.getJoinedChannelList().contains(nick));
            order.add("reserve");
            return () -> {
                org.junit.Assert.assertTrue(connection.getJoinedChannelList().contains(nick));
                order.add("resolve");
            };
        });
        new MessageCommandHandler().handleLocal(connection,new MessagePrefix("self"),"PRIVMSG",
                Arrays.asList("NewNick","Ciao"),Collections.emptyMap(),
                MessageInfo.DeliveryState.UNCONFIRMED,null);
        assertEquals(Arrays.asList("reserve","resolve"),order);
        assertMessageStored((SimpleMessageStorageApi) connection.getMessageStorageApi(),"NewNick");
    }

    @Test
    public void outgoingChannelMessagesDoNotInvokePrivateRoute() throws Exception {
        ServerConnectionData connection = createConnection();
        connection.onChannelJoined("#channel");
        connection.setPrivateLocalEchoListener(nick -> {
            org.junit.Assert.fail("Channel message routed as PVT");
            return null;
        });
        new MessageCommandHandler().handleLocal(connection,new MessagePrefix("self"),"PRIVMSG",
                Arrays.asList("#channel","Ciao"),Collections.emptyMap(),
                MessageInfo.DeliveryState.UNCONFIRMED,null);
        assertMessageStored((SimpleMessageStorageApi)connection.getMessageStorageApi(),"#channel");
    }

    private ServerConnectionData createConnection() {
        ServerConnectionData connection = new ServerConnectionData();
        connection.setUserInfoApi(new SimpleUserInfoApi());
        connection.setMessageStorageApi(new SimpleMessageStorageApi());
        connection.setUserNick("self");
        return connection;
    }

    private void handleSelfMessage(ServerConnectionData connection, String target, String text)
            throws Exception {
        new MessageCommandHandler().handle(connection, new MessagePrefix("self"), "PRIVMSG",
                Arrays.asList(target, text), Collections.emptyMap());
    }

    private void assertMessageStored(SimpleMessageStorageApi messages, String target)
            throws Exception {
        assertEquals(1, messages.getMessages(target, 10, new MessageFilterOptions(), null,
                null, null).get().getMessages().size());
        assertEquals(MessageInfo.MessageType.NORMAL, messages.getMessages(target, 10,
                new MessageFilterOptions(), null, null, null).get().getMessages().get(0).getType());
    }
}
