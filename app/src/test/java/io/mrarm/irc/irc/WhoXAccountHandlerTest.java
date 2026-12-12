package io.mrarm.irc.irc;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WhoXAccountHandlerTest {

    @Test
    public void disconnectKeepsHistoricalIdentityButClearsCurrentPresence() {
        WhoXAccountHandler handler = new WhoXAccountHandler();
        handler.remember("Resilienza_out", "resilienza");

        assertEquals("resilienza", handler.getAccount("RESILIENZA_OUT"));
        assertFalse(handler.snapshotCurrentAccounts().isEmpty());

        handler.onDisconnected();

        assertEquals("resilienza", handler.getAccount("Resilienza_out"));
        assertTrue(handler.snapshotCurrentAccounts().isEmpty());
    }

    @Test
    public void observedNickChangeMovesCurrentIdentityAndKeepsHistory() {
        WhoXAccountHandler handler = new WhoXAccountHandler();
        handler.remember("OldNick", "account");
        handler.renameNick("OldNick", "NewNick");

        assertEquals("account", handler.getAccount("OldNick"));
        assertEquals("account", handler.getAccount("NewNick"));

        Map<String, String> current = handler.snapshotCurrentAccounts();
        assertFalse(containsNick(current, "OldNick"));
        assertTrue(containsNick(current, "NewNick"));
    }

    private static boolean containsNick(Map<String, String> values, String nick) {
        for (String key : values.keySet()) {
            if (key.equalsIgnoreCase(nick))
                return true;
        }
        return false;
    }
    @Test public void requestLocalScanRejectsReplayAndUnrelatedTokens() throws Exception {
        WhoXAccountHandler handler=new WhoXAccountHandler();
        java.util.Map<String,String> observed=new java.util.LinkedHashMap<>();
        java.util.concurrent.atomic.AtomicInteger completed=new java.util.concurrent.atomic.AtomicInteger();
        String token=handler.begin("#test",completed::incrementAndGet,observed::put);
        io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
        io.mrarm.chatlib.irc.MessagePrefix server=new io.mrarm.chatlib.irc.MessagePrefix("irc.example.net");
        java.util.List<String> row=java.util.Arrays.asList("me",token,"NewNick","acct");
        handler.handle(data,server,"354",java.util.Arrays.asList("me","invalid","Other","acct"),java.util.Collections.emptyMap());
        handler.handle(data,server,"354",row,java.util.Collections.singletonMap("batch","history"));
        handler.handle(data,new io.mrarm.chatlib.irc.MessagePrefix("user!ident@host"),"354",row,java.util.Collections.emptyMap());
        assertTrue(observed.isEmpty());
        handler.handle(data,server,"354",row,java.util.Collections.emptyMap());
        assertEquals("acct",observed.get("NewNick"));
        assertEquals("acct",data.getIdentityCache().get("NewNick").account);
        handler.handle(data,server,"315",java.util.Arrays.asList("me","#test","done"),java.util.Collections.emptyMap());
        assertEquals(1,completed.get());
        handler.handle(data,server,"354",java.util.Arrays.asList("me",token,"Other","acct"),java.util.Collections.emptyMap());
        assertEquals(1,observed.size());
    }

}
