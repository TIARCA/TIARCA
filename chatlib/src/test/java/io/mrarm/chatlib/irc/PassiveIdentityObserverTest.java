package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class PassiveIdentityObserverTest {
    @Test public void parserDeliversLiveObservedFieldsNotMessageContent() throws Exception {
        ServerConnectionData data=new ServerConnectionData();
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        List<List<String>> rows=new ArrayList<>();
        data.setPassiveIdentityObserver((mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,event,at)->
                rows.add(Arrays.asList(nick,ident,host,account,newNick,newIdent,newHost,newAccount,event)));
        MessageHandler handler=new MessageHandler(data);
        handler.handleLine("@account=account1 :Alice!abcdef@cloak.host PRIVMSG #room :message not stored by observer");
        handler.handleLine(":Alice!abcdef@cloak.host PRIVMSG #room :no account tag");
        handler.handleLine(":Bob!abcdef@cloak.host JOIN #room account2 :real name not stored");
        assertEquals("account1",rows.get(0).get(3));
        assertNull(rows.get(1).get(3));
        assertEquals("account2",rows.get(2).get(3));
        assertEquals("JOIN",rows.get(2).get(8));
        handler.handleLine(":Bob!abcdef@cloak.host NICK :NewBob");
        assertEquals("NewBob",rows.get(3).get(4));
        assertEquals("NICK_CHANGE",rows.get(3).get(8));
        handler.handleLine("@batch=history :Alice!abcdef@cloak.host PRIVMSG #room :old");
        handler.handleLine("@time=2020-01-01T00:00:00.000Z :Alice!abcdef@cloak.host PRIVMSG #room :old");
        assertEquals(4,rows.size());
    }
    @Test public void onlyExpectedWhoxTokenIsObserved() throws Exception {
        ServerConnectionData data=new ServerConnectionData();
        List<String> nicks=new ArrayList<>();
        data.setPassiveIdentityObserver((mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,event,at)->
                nicks.add(nick));
        MessageHandler handler=new MessageHandler(data);
        handler.handleLine(":irc.example 354 me 042 ident host Bob H account");
        assertTrue(nicks.isEmpty());
        data.getIdentityCache().expectWhox();
        handler.handleLine(":irc.example 354 me 999 ident host Bob H account");
        assertTrue(nicks.isEmpty());
        handler.handleLine(":irc.example 354 me 042 ident host Bob H account");
        handler.handleLine(":irc.example 352 me #room ident host irc.example Alice H :0 Alice");
        assertEquals(Arrays.asList("Bob","Alice"),nicks);
    }
}
