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
}
