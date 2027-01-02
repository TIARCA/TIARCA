package io.mrarm.irc.lua;

import org.junit.Test;
import static org.junit.Assert.*;

public class LuaHarvesterQueuePolicyTest {
    private LuaScriptStore.Script script(String name,boolean storage) {
        return new LuaScriptStore.Script("id", name, "hash", java.util.Collections.singletonList("network"),
                true, false, true, false, storage, null);
    }

    @Test public void harvesterScopeMatchesCommittedConfiguration() {
        assertFalse(LuaScriptStore.harvesterScope(null,"#room"));
        assertFalse(LuaScriptStore.harvesterScope("0;#room","#room"));
        assertTrue(LuaScriptStore.harvesterScope("1;#room,#other","#ROOM"));
        assertFalse(LuaScriptStore.harvesterScope("1;#room","#other"));
        assertTrue(LuaScriptStore.harvesterScope("invalid","#room"));
        assertTrue(LuaScriptStore.harvesterScope("0;invalid","#room"));
    }

    @Test public void publicObservationRecoveryUsesConsentNotScriptNameExceptLiveAutoMod() {
        assertTrue(LuaScriptDispatcher.passiveInbox(script("harvester.lua",true)));
        assertFalse(LuaScriptDispatcher.passiveInbox(script("harvester.lua",false)));
        assertFalse(LuaScriptDispatcher.passiveInbox(script("automod_v4.lua",true)));
        assertTrue(LuaScriptDispatcher.passiveInbox(script("other.lua",true)));
        assertFalse(LuaScriptDispatcher.passiveInbox(null));
    }
}
