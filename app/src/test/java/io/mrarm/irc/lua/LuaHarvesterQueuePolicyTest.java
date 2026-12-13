package io.mrarm.irc.lua;

import org.junit.Test;
import static org.junit.Assert.*;

public class LuaHarvesterQueuePolicyTest {
    private LuaScriptStore.Script script(String name,boolean storage) {
        return new LuaScriptStore.Script("id", name, "hash", java.util.Collections.singletonList("network"),
                true, false, true, false, storage, null);
    }

    @Test public void onlyInstalledHarvesterWithStorageUsesCollectorQueue() {
        assertTrue(LuaScriptDispatcher.queuedHarvester(script("harvester.lua",true)));
        assertFalse(LuaScriptDispatcher.queuedHarvester(script("harvester.lua",false)));
        assertFalse(LuaScriptDispatcher.queuedHarvester(script("automod_v4.lua",true)));
        assertFalse(LuaScriptDispatcher.queuedHarvester(script("other.lua",true)));
        assertFalse(LuaScriptDispatcher.queuedHarvester(null));
    }
}
