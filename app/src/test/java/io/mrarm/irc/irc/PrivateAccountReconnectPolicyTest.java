package io.mrarm.irc.irc;

import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.Test;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.junit.Assert.*;

public class PrivateAccountReconnectPolicyTest {
    private static Map<String,String> pairs(String... values) {
        Map<String,String> map=new LinkedHashMap<>();
        for(int i=0;i<values.length;i+=2)map.put(values[i],values[i+1]);
        return map;
    }

    @Test public void sameAuthenticatedAccountUsesServerCaseMapping() {
        assertEquals("NewNick",PrivateAccountReconnectPolicy.findRenames(
                Arrays.asList("OldNick"),pairs("OldNick","A[cct"),
                pairs("NewNick","a{cct"),IRCCaseMapping.RFC1459).get("OldNick"));
        assertTrue(PrivateAccountReconnectPolicy.findRenames(
                Arrays.asList("OldNick"),pairs("OldNick","A[cct"),
                pairs("NewNick","a{cct"),IRCCaseMapping.ASCII).isEmpty());
    }
    @Test public void oldNickPresenceEvenWithoutAccountPreventsRename() {
        assertTrue(PrivateAccountReconnectPolicy.findRenames(
                Arrays.asList("OldNick"),pairs("OldNick","acct"),
                pairs("OLDNICK","0","NewNick","acct"),IRCCaseMapping.RFC1459).isEmpty());
    }
    @Test public void neverChooseAmongClonesOrAnOpenDestination() {
        assertTrue(PrivateAccountReconnectPolicy.findRenames(
                Arrays.asList("OldNick"),pairs("OldNick","acct"),
                pairs("NewNick","acct","Clone","acct"),IRCCaseMapping.RFC1459).isEmpty());
        assertTrue(PrivateAccountReconnectPolicy.findRenames(
                Arrays.asList("OldNick","NewNick"),pairs("OldNick","acct"),
                pairs("NewNick","acct"),IRCCaseMapping.RFC1459).isEmpty());
    }
    @Test public void neverMoveTwoHistoricalQueriesToOneNickname() {
        assertTrue(PrivateAccountReconnectPolicy.findRenames(
                Arrays.asList("OldNick","OlderNick"),pairs("OldNick","acct","OlderNick","ACCT"),
                pairs("NewNick","acct"),IRCCaseMapping.RFC1459).isEmpty());
    }
    @Test public void noUnverifiedOrUnauthenticatedAccountCanAuthorizeMove() {
        for(String account:new String[]{null,"","*","0"}) {
            assertFalse(PrivateAccountReconnectPolicy.authenticated(account));
            assertTrue(PrivateAccountReconnectPolicy.findRenames(
                    Arrays.asList("OldNick"),pairs("OldNick",account),
                    pairs("NewNick",account),IRCCaseMapping.RFC1459).isEmpty());
        }
    }
}
