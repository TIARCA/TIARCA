package io.mrarm.irc.lua;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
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

    /** Worker-owned replies waiting for an earlier deletion to complete. */
    static final class Waiters {
        private static final class Waiting {
            final BooleanSupplier valid;
            final Runnable reply;
            Waiting(BooleanSupplier valid,Runnable reply) {
                this.valid=valid;this.reply=reply;
            }
        }
        private final Map<String,Waiting> waiting=new HashMap<>();
        boolean offer(String script,BooleanSupplier valid,Runnable reply) {
            if(!valid.getAsBoolean())return false;
            Waiting previous=waiting.get(script);
            // Preserve a current reply; replace only one invalidated by a reset.
            if(previous==null||!previous.valid.getAsBoolean())
                waiting.put(script,new Waiting(valid,reply));
            return true;
        }
        Runnable remove(String script) {
            Waiting entry=waiting.remove(script);
            return entry==null?null:entry.reply;
        }
        void clear() {waiting.clear();}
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
    boolean onlyCommitted(String script) {
        for(Entry entry:pending.values())
            if(entry.script.equals(script)&&!entry.committed)return false;
        return true;
    }
    /** Only the verified passive sample protocol may cross a deferred deletion. */
    static boolean passiveSampleReply(boolean v4,boolean prepared,String script,String replyScript,
                                      String status,List<String> actions) {
        if(!v4||!script.equals(replyScript)||!"OK".equals(status)||actions==null||
                actions.size()!=3||!"store".equals(actions.get(0))||actions.get(2)==null)
            return false;
        if(LuaAutoModSamples.REQUEST.equals(actions.get(1)))
            return !prepared&&actions.get(2).startsWith("!");
        return prepared&&LuaAutoModSamples.DONE.equals(actions.get(1));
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
