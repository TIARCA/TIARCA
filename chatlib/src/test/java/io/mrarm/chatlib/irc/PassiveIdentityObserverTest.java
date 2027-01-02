package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class PassiveIdentityObserverTest {
    @Test public void realNameFlowsOnlyFromObservedJoinWhoWhoxAndWhoisFields() throws Exception {
        ServerConnectionData data=new ServerConnectionData();
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        List<String> names=new ArrayList<>();
        data.setPassiveIdentityObserver(new PassiveIdentityObserver() {
            @Override public void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                    String newNick,String newIdent,String newHost,String newAccount,String event,long at) { }
            @Override public void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                    String newNick,String newIdent,String newHost,String newAccount,String event,long at,String realname) {
                names.add(realname);
            }
        });
        MessageHandler handler=new MessageHandler(data);
        handler.handleLine(":Join!ident@host JOIN #room account :  Jöhn Δ  ");
        handler.handleLine(":irc.example 352 me #room ident2 host2 irc.example Who H :0 Who Name");
        data.getIdentityCache().expectWhox();
        handler.handleLine(":irc.example 354 me 042 ident3 host3 Whox H account3 :Whox Name");
        assertTrue(data.getWhoSnapshotCollector().begin("#room","642",ignored->{ }));
        handler.handleLine(":irc.example 354 me 642 ident5 host5 Snapshot H account5 :Snapshot Name");
        handler.handleLine(":irc.example 311 me Whois ident4 host4 * :Whois Name");
        handler.handleLine(":irc.example 318 me Whois :End of WHOIS");
        assertEquals(java.util.Arrays.asList("  Jöhn Δ  ","Who Name","Whox Name","Snapshot Name","Whois Name"),names);
    }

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
    @Test public void joiningAndLeavingAdditionalSharedChannelsDoesNotSplitSession() throws Exception {
        ServerConnectionData data=new ServerConnectionData();
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#one");
        data.onChannelJoined("#two");
        List<String> events=new ArrayList<>();
        data.setPassiveIdentityObserver((mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,event,at)->events.add(event));
        MessageHandler handler=new MessageHandler(data);
        handler.handleLine(":Ugt!tw4nyzWpL@host JOIN #one");
        handler.handleLine(":Ugt!tw4nyzWpL@host JOIN #two");
        handler.handleLine(":Ugt!tw4nyzWpL@host PART #one :bye");
        handler.handleLine(":Ugt!tw4nyzWpL@host PART #two :bye");
        assertEquals(Arrays.asList("JOIN",null,null,"PART"),events);
    }

    @Test public void whoisProducesOneCompleteObservationAndNeverStoresFragments() throws Exception {
        ServerConnectionData data=new ServerConnectionData();
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        List<List<String>> rows=new ArrayList<>();
        data.setPassiveIdentityObserver((mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,event,at)->
                rows.add(Arrays.asList(nick,ident,host,account)));
        MessageHandler handler=new MessageHandler(data);
        handler.handleLine(":irc.example 311 me Alice abcdef cloak.host * :Alice");
        handler.handleLine(":irc.example 330 me Alice account1 :is logged in as");
        assertTrue(rows.isEmpty());
        handler.handleLine(":irc.example 318 me Alice :End of WHOIS");
        assertEquals(Arrays.asList(Arrays.asList("Alice","abcdef","cloak.host","account1")),rows);
        handler.handleLine(":irc.example 311 me Alice otherid other.host * :Alice");
        handler.handleLine(":irc.example 330 me Alice oldaccount :is logged in as");
        handler.handleLine(":irc.example 311 me Alice newid new.host * :Alice");
        handler.handleLine(":irc.example 318 me Alice :End of WHOIS");
        assertEquals(Arrays.asList("Alice","newid","new.host",null),rows.get(1));
        handler.handleLine("@batch=history :irc.example 311 me Bob abcdef cloak.host * :Bob");
        handler.handleLine(":irc.example 330 me Bob account2 :is logged in as");
        handler.handleLine(":irc.example 318 me Bob :End of WHOIS");
        assertEquals(2,rows.size());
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
