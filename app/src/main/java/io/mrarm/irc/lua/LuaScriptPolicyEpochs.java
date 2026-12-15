package io.mrarm.irc.lua;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Process-local consent revisions. Updating one installed script cannot
 * invalidate another script's durable observations or committed actions. */
final class LuaScriptPolicyEpochs {
    private static final class State {
        final LuaScriptStore.Script script;
        final int epoch;
        State(LuaScriptStore.Script script,int epoch){this.script=script;this.epoch=epoch;}
    }
    private final Map<String,State> states=new HashMap<>();
    private int sequence;

    static boolean same(LuaScriptStore.Script a,LuaScriptStore.Script b) {
        return a==b||(a!=null&&b!=null&&a.id.equals(b.id)&&a.name.equals(b.name)&&
                java.util.Objects.equals(a.inboxKey(),b.inboxKey())&&a.serverIds.equals(b.serverIds)&&
                a.enabled==b.enabled&&a.allowSend==b.allowSend&&
                a.allowUserInfo==b.allowUserInfo&&a.allowModeration==b.allowModeration&&
                a.allowStorage==b.allowStorage);
    }

    synchronized int current(String id,LuaScriptStore.Script script) {
        if(script==null) {
            states.remove(id);
            return ++sequence;
        }
        State before=states.get(id);
        if(before!=null&&same(before.script,script))return before.epoch;
        State next=new State(script,++sequence);
        states.put(id,next);
        return next.epoch;
    }
    synchronized Set<String> ids(){return new HashSet<>(states.keySet());}
    synchronized void clear(){states.clear();}
}
