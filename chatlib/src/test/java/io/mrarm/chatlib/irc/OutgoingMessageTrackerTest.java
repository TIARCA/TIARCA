package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageInfo.DeliveryState;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.irc.handlers.MessageCommandHandler;
import io.mrarm.chatlib.message.SimpleMessageStorageApi;
import io.mrarm.chatlib.user.SimpleUserInfoApi;
import static org.junit.Assert.*;

public class OutgoingMessageTrackerTest {
    private ServerConnectionData connection() {
        ServerConnectionData c = new ServerConnectionData();
        c.setUserInfoApi(new SimpleUserInfoApi());
        c.setMessageStorageApi(new SimpleMessageStorageApi());
        c.setUserNick("self");
        return c;
    }
    private void local(ServerConnectionData c, String target, String text, Map<String,String> tags,
                       DeliveryState state) throws Exception {
        new MessageCommandHandler().handleLocal(c, new MessagePrefix("self"), "PRIVMSG",
                Arrays.asList(target, text), tags, state, null);
    }
    private List<MessageInfo> messages(ServerConnectionData c, String target) throws Exception {
        return c.getMessageStorageApi().getMessages(target, 10, new MessageFilterOptions(),
                null, null, null).get().getMessages();
    }
    @Test public void localIdentitySurvivesFailedSendAndCacheReset() throws Exception {
        ServerConnectionData c=connection();
        c.getIdentityCache().note("self","ident","host","account");
        MessagePrefix sender=new MessagePrefix(c);
        c.getIdentityCache().clear();
        new MessageCommandHandler().handleLocal(c,sender,"PRIVMSG",Arrays.asList("Mario","test"),
                Collections.emptyMap(),DeliveryState.FAILED,"IO");
        MessageInfo m=messages(c,"Mario").get(0);
        assertEquals(DeliveryState.FAILED,m.getDeliveryState());
        assertEquals("account",m.getSender().getObservedAccount());
        assertEquals("ident",m.getSender().getUser());
        assertEquals("host",m.getSender().getHost());
    }
    @Test public void echoReplacesPendingAndKeepsReplyId() throws Exception {
        ServerConnectionData c = connection();
        Map<String,String> tags = new HashMap<>();
        tags.put("+reply", "original");
        local(c,"Mario","Mario: ciao",tags,DeliveryState.PENDING);
        assertEquals(DeliveryState.PENDING,messages(c,"Mario").get(0).getDeliveryState());
        tags.put("msgid","server-id");
        new MessageCommandHandler().handle(c,new MessagePrefix("self!u@host"),"PRIVMSG",
                Arrays.asList("Mario","Mario: ciao"),tags);
        List<MessageInfo> rows = messages(c,"Mario");
        assertEquals(1,rows.size());
        assertEquals(DeliveryState.CONFIRMED,rows.get(0).getDeliveryState());
        assertEquals("server-id",rows.get(0).getIrcMessageId());
        assertEquals("original",rows.get(0).getReplyToIrcMessageId());
    }
    @Test public void callerIdRejectsOnlyMatchingTargetAnd717DoesNotRejectAgain() throws Exception {
        ServerConnectionData c = connection();
        local(c,"Mario","one",Collections.emptyMap(),DeliveryState.PENDING);
        local(c,"Mario","two",Collections.emptyMap(),DeliveryState.PENDING);
        local(c,"Anna","three",Collections.emptyMap(),DeliveryState.PENDING);
        c.getOutgoingMessages().noteNumeric("716",Arrays.asList("self","Mario","blocked"));
        c.getOutgoingMessages().noteNumeric("717",Arrays.asList("self","Mario","notified"));
        List<MessageInfo> rows = messages(c,"Mario");
        assertEquals(2,rows.size());
        assertEquals(1,rows.stream().filter(m -> m.getDeliveryState()==DeliveryState.FAILED).count());
        assertEquals(1,rows.stream().filter(m -> m.getDeliveryState()==DeliveryState.PENDING).count());
        assertEquals(DeliveryState.PENDING,messages(c,"Anna").get(0).getDeliveryState());
        c.getOutgoingMessages().disconnected();
        assertEquals(DeliveryState.UNCONFIRMED,messages(c,"Anna").get(0).getDeliveryState());
    }
    @Test public void noEchoDoesNotPretendToBeConfirmed() throws Exception {
        ServerConnectionData c = connection();
        local(c,"Mario","hello",Collections.emptyMap(),DeliveryState.UNCONFIRMED);
        assertEquals(DeliveryState.UNCONFIRMED,messages(c,"Mario").get(0).getDeliveryState());
        c.getOutgoingMessages().noteNumeric("716",Arrays.asList("self","Mario","blocked"));
        assertEquals(DeliveryState.FAILED,messages(c,"Mario").get(0).getDeliveryState());
    }
    @Test public void sameTextFromAnotherUserDoesNotConfirm() throws Exception {
        ServerConnectionData c = connection();
        c.onChannelJoined("#test");
        local(c,"#test","hello",Collections.emptyMap(),DeliveryState.PENDING);
        new MessageCommandHandler().handle(c,new MessagePrefix("other!u@host"),"PRIVMSG",
                Arrays.asList("#test","hello"),Collections.emptyMap());
        assertEquals(2,messages(c,"#test").size());
        assertEquals(1,messages(c,"#test").stream().filter(m -> m.getDeliveryState()==DeliveryState.PENDING).count());
        c.getOutgoingMessages().disconnected();
    }
    @Test public void identicalMessagesAreReconciledOneAtATime() throws Exception {
        ServerConnectionData c = connection();
        local(c,"Mario","hello",Collections.emptyMap(),DeliveryState.PENDING);
        local(c,"Mario","hello",Collections.emptyMap(),DeliveryState.PENDING);
        for (String id : Arrays.asList("one", "two")) {
            Map<String,String> tags = Collections.singletonMap("msgid",id);
            new MessageCommandHandler().handle(c,new MessagePrefix("self!u@host"),"PRIVMSG",
                    Arrays.asList("Mario","hello"),tags);
        }
        assertEquals(2,messages(c,"Mario").size());
        assertEquals(2,messages(c,"Mario").stream().filter(m -> m.getDeliveryState()==DeliveryState.CONFIRMED).count());
    }

    @Test public void ambiguousRejectionWithoutEchoDoesNotMarkWrongMessageFailed() throws Exception {
        ServerConnectionData c = connection();
        local(c,"Mario","first",Collections.emptyMap(),DeliveryState.UNCONFIRMED);
        local(c,"Mario","second",Collections.emptyMap(),DeliveryState.UNCONFIRMED);
        c.getOutgoingMessages().noteNumeric("716",Arrays.asList("self","Mario","blocked"));
        assertEquals(2,messages(c,"Mario").stream().filter(m ->
                m.getDeliveryState()==DeliveryState.UNCONFIRMED).count());
        c.getOutgoingMessages().disconnected();
    }
}
