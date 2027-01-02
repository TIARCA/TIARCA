package io.mrarm.irc.irc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WhoXAccountHandlerTest {

    @Test public void requestLocalScanRejectsReplayAndUnrelatedTokens() throws Exception {
        WhoXAccountHandler handler=new WhoXAccountHandler();
        java.util.Map<String,String> observed=new java.util.LinkedHashMap<>();
        java.util.concurrent.atomic.AtomicInteger completed=new java.util.concurrent.atomic.AtomicInteger();
        String token=handler.begin("#test",completed::incrementAndGet,observed::put);
        io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
        io.mrarm.chatlib.irc.MessagePrefix server=new io.mrarm.chatlib.irc.MessagePrefix("irc.example.net");
        java.util.List<String> row=java.util.Arrays.asList("me",token,"ident","host","NewNick","H","acct","Real Name Δ");
        handler.handle(data,server,"354",java.util.Arrays.asList("me","invalid","ident","host","Other","H","acct"),java.util.Collections.emptyMap());
        handler.handle(data,server,"354",row,java.util.Collections.singletonMap("batch","history"));
        handler.handle(data,new io.mrarm.chatlib.irc.MessagePrefix("user!ident@host"),"354",row,java.util.Collections.emptyMap());
        assertTrue(observed.isEmpty());
        org.junit.Assert.assertNull(data.getIdentityCache().get("NewNick"));
        handler.handle(data,server,"354",row,java.util.Collections.emptyMap());
        assertEquals("acct",observed.get("NewNick"));
        assertEquals("acct",data.getIdentityCache().get("NewNick").account);
        assertEquals("ident",data.getIdentityCache().get("NewNick").ident);
        assertEquals("host",data.getIdentityCache().get("NewNick").host);
        assertEquals("Real Name Δ",data.getIdentityCache().get("NewNick").realname);
        handler.handle(data,server,"315",java.util.Arrays.asList("me","#test","done"),java.util.Collections.emptyMap());
        assertEquals(1,completed.get());
        handler.handle(data,server,"354",java.util.Arrays.asList("me",token,"ident","host","Other","H","acct"),java.util.Collections.emptyMap());
        assertEquals(1,observed.size());
        org.junit.Assert.assertNull(data.getIdentityCache().get("Other"));
    }


    @Test public void logoutAndDisconnectedRequestsDoNotRetainOldAccounts() throws Exception {
        WhoXAccountHandler handler=new WhoXAccountHandler();
        io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
        io.mrarm.chatlib.irc.MessagePrefix server=new io.mrarm.chatlib.irc.MessagePrefix("irc.example.net");
        String token=handler.begin("#test",null);
        assertEquals("WHO #test %tuhnfar,"+token,WhoXAccountHandler.query("#test",token));
        data.getIdentityCache().note("Nick","old","host","oldAcct");
        handler.handle(data,server,"354",java.util.Arrays.asList("me",token,"new","other","Nick","H","0"),
                java.util.Collections.emptyMap());
        org.junit.Assert.assertNull(data.getIdentityCache().get("Nick").account);
        assertTrue(data.getIdentityCache().get("Nick").accountKnown);
        assertEquals("new",data.getIdentityCache().get("Nick").ident);
        handler.onDisconnected();
        handler.handle(data,server,"354",java.util.Arrays.asList("me",token,"new","other","Nick","H","oldAcct"),
                java.util.Collections.emptyMap());
        org.junit.Assert.assertNull(data.getIdentityCache().get("Nick").account);
    }
}
