package io.mrarm.irc.lua;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Worker-owned pending FIFO deletions, independent of Lua callback tickets. */
final class LuaInboxDeletions {
    static final class Entry {
        final long id;
        final String script,source;
        final boolean committed;
        Entry(long id,String script,String source,boolean committed) {
            this.id=id;this.script=script;this.source=source;this.committed=committed;
        }
    }

    private final Map<Long,Entry> pending=new LinkedHashMap<>();
    private long retryDelayMs=1000L;
    void add(long id,String script,String source,boolean committed) {
        Entry previous=pending.get(id);
        if(previous!=null) {
            if(!previous.script.equals(script)||!previous.source.equals(source)||previous.committed!=committed)
                throw new IllegalStateException("Conflicting inbox deletion");
            return;
        }
        pending.put(id,new Entry(id,script,source,committed));
    }
    List<Entry> snapshot(boolean committed) {
        List<Entry> result=new ArrayList<>();
        for(Entry entry:pending.values())if(entry.committed==committed)result.add(entry);
        return result;
    }
    boolean hasScript(String script) {
        for(Entry entry:pending.values())if(entry.script.equals(script))return true;
        return false;
    }
    /** Keep the entry until all post-delete bookkeeping has succeeded. */
    boolean finish(Entry entry,BooleanSupplier bookkeeping) {
        if(pending.get(entry.id)!=entry)throw new IllegalStateException("Unknown inbox deletion");
        boolean result=bookkeeping.getAsBoolean();
        pending.remove(entry.id);
        return result;
    }
    long nextRetryDelayMs() {
        long delay=retryDelayMs;
        retryDelayMs=Math.min(30000L,retryDelayMs*2);
        return delay;
    }
    void resetRetryDelay() {retryDelayMs=1000L;}
    void remove(long id) {pending.remove(id);}
}
