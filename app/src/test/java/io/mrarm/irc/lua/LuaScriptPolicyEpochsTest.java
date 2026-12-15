package io.mrarm.irc.lua;

import org.junit.Test;
import static org.junit.Assert.*;

public class LuaScriptPolicyEpochsTest {
    private LuaScriptStore.Script script(String id,String hash,boolean send) {
        return new LuaScriptStore.Script(id, "automod_v4.lua", hash, java.util.Collections.singletonList("network"),
                true, send, true, true, true, null);
    }

    @Test public void changingOneScriptDoesNotInvalidateAnother() {
        LuaScriptPolicyEpochs p=new LuaScriptPolicyEpochs();
        int a=p.current("a",script("a","original",true));
        int b=p.current("b",script("b","original",true));
        assertEquals(a,p.current("a",script("a","original",true)));
        assertNotEquals(a,p.current("a",script("a","updated",true)));
        assertEquals(b,p.current("b",script("b","original",true)));
        int changed=p.current("b",script("b","original",false));
        assertNotEquals(b,changed);
        assertNotEquals(b,p.current("b",script("b","original",true)));
        assertNotEquals(changed,p.current("b",null));
        p.clear();
        assertNotEquals(a,p.current("a",script("a","original",true)));
    }
    @Test public void explicitReapprovalChangesDurableReceiptScopeEvenWithSameSource(){
        LuaScriptStore.Script old=script("a","hash",true);
        LuaScriptStore.Script approved=old.configured(old.serverIds,true,true,true,true,true,"");
        LuaScriptStore.Script again=approved.configured(approved.serverIds,true,true,true,true,true,"");
        assertNotEquals(approved.inboxKey(),again.inboxKey());
        assertFalse(LuaScriptPolicyEpochs.same(approved,again));
        assertEquals(old.sha256,approved.withoutApprovals().inboxKey());
    }

    @Test public void delayedEventCannotAdoptChangedSourceNetworkOrConsent() {
        LuaScriptStore.Script old=new LuaScriptStore.Script("id","script.lua","hash",
                java.util.Collections.singletonList("net"),true,true,true,true,true,null);
        assertTrue(LuaScriptDispatcher.sameEventPolicy(old,old,"net","message",null));
        assertTrue(LuaScriptDispatcher.sameEventPolicy(old,old,"net","account",null));
        assertFalse(LuaScriptDispatcher.sameEventPolicy(old,old,"other","message",null));
        LuaScriptStore.Script revoked=old.configured(old.serverIds,true,true,false,true,true,null);
        assertFalse(LuaScriptDispatcher.sameEventPolicy(old,revoked,"net","message",null));
        assertFalse(LuaScriptDispatcher.sameEventPolicy(revoked,revoked,"net","account",null));
        assertFalse(LuaScriptDispatcher.sameEventPolicy(revoked,revoked,"net","chghost",null));
        assertTrue(LuaScriptDispatcher.sameEventPolicy(revoked,revoked,"net","message",null));
        LuaScriptStore.Script noStorage=old.configured(old.serverIds,true,true,true,true,false,null);
        assertFalse(LuaScriptDispatcher.sameEventPolicy(noStorage,noStorage,"net","journal_status",null));
        assertFalse(LuaScriptDispatcher.sameEventPolicy(old,noStorage,"net","message",null));
        LuaScriptStore.Script replacement=new LuaScriptStore.Script("id","script.lua","new-hash",
                old.serverIds,true,true,true,true,true,null);
        assertFalse(LuaScriptDispatcher.sameEventPolicy(old,replacement,"net","message",null));
        assertFalse(LuaScriptDispatcher.sameEventPolicy(old,null,"net","message",null));
        LuaIdentityQuery query=LuaIdentityQuery.parse("#room",
                String.join("\t","r","token","0","100","","","","","+",""));
        assertNotNull(query);
        assertTrue(LuaScriptDispatcher.sameEventPolicy(old,old,"net","identity",query));
        assertFalse(LuaScriptDispatcher.sameEventPolicy(revoked,revoked,"net","identity",query));
    }

}
