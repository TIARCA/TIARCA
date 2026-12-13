package io.mrarm.irc.lua;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Ordinary reservations are bounded; AutoMod and Harvester retain independent serial deferred work. */
final class LuaDispatchSlots {
    static final class Ticket {
        final String script, server;
        final boolean serial, autoMod, harvester;
        Runnable task;
        long inboxId;
        String inboxSource;
        int inboxEpoch;
        boolean preserveInbox;
        LuaInboxBatch inboxBatch;
        Ticket(String script, String server, boolean serial, boolean autoMod, boolean harvester) {
            this.script=script;this.server=server;this.serial=serial;
            this.autoMod=autoMod;this.harvester=harvester;
        }
    }

    private final int capacity;
    private int ordinary, autoMod, autoModPeak, harvester, harvesterPeak;
    private final Set<Ticket> live = new HashSet<>();
    private final Map<String, Ticket> active = new HashMap<>();
    private final Map<String, ArrayDeque<Ticket>> waiting = new HashMap<>();

    LuaDispatchSlots(int capacity) { this.capacity = capacity; }

    synchronized Ticket reserve(String script, String server, boolean serial) {
        return reserve(script, server, serial, false);
    }

    synchronized Ticket reserve(String script, String server, boolean serial, boolean autoMod) {
        return reserve(script,server,serial,autoMod,false);
    }

    synchronized Ticket reserve(String script,String server,boolean serial,boolean autoMod,boolean harvester) {
        if(autoMod&&harvester)throw new IllegalArgumentException("Conflicting queue classes");
        if((autoMod||harvester)&&!serial)throw new IllegalArgumentException("Deferred scripts must be serialized");
        if(!autoMod&&!harvester&&ordinary>=capacity)return null;
        Ticket ticket=new Ticket(script,server,serial,autoMod,harvester);
        live.add(ticket);
        if(autoMod)autoModPeak=Math.max(autoModPeak,++this.autoMod);
        else if(harvester)harvesterPeak=Math.max(harvesterPeak,++this.harvester);
        else ordinary++;
        return ticket;
    }

    synchronized int ordinarySize() { return ordinary; }
    synchronized int autoModSize() { return autoMod; }
    synchronized int autoModPeak() { return autoModPeak; }
    synchronized int harvesterSize() { return harvester; }
    synchronized int harvesterPeak() { return harvesterPeak; }

    synchronized boolean valid(Ticket ticket) { return live.contains(ticket); }
    synchronized int size() { return live.size(); }

    /** Returns work ready to run now, or retains it in the per-script FIFO. */
    synchronized Runnable submit(Ticket ticket, Runnable task) {
        if (!live.contains(ticket)) return null;
        if (!ticket.serial) return task;
        if (active.containsKey(ticket.script)) {
            ticket.task = task;
            waiting.computeIfAbsent(ticket.script, ignored -> new ArrayDeque<>()).add(ticket);
            return null;
        }
        active.put(ticket.script, ticket);
        return task;
    }

    /** Replace a completed active row with the next row of its disk batch,
     * ahead of any later serial command. Old replies cannot affect the new ticket. */
    synchronized Ticket continueInbox(Ticket old,String server) {
        if(!old.autoMod||!old.serial||!live.contains(old)||active.get(old.script)!=old)return null;
        Ticket next=new Ticket(old.script,server,true,true,false);
        live.remove(old);live.add(next);active.put(old.script,next);
        return next;
    }

    /** Idempotent, including stale replies after reset. */
    synchronized Runnable finish(Ticket ticket) {
        if (!live.remove(ticket)) return null;
        if(ticket.autoMod)autoMod--;
        else if(ticket.harvester)harvester--;
        else ordinary--;
        if (!ticket.serial) return null;
        if (active.get(ticket.script) != ticket) {
            ArrayDeque<Ticket> queue = waiting.get(ticket.script);
            if (queue != null) {
                queue.remove(ticket);
                if (queue.isEmpty()) waiting.remove(ticket.script);
            }
            ticket.task = null;
            return null;
        }
        active.remove(ticket.script);
        ArrayDeque<Ticket> queue = waiting.get(ticket.script);
        if (queue == null) return null;
        while (!queue.isEmpty()) {
            Ticket next = queue.removeFirst();
            if (live.contains(next)) {
                active.put(next.script, next);
                Runnable task = next.task;
                next.task = null;
                if (queue.isEmpty()) waiting.remove(ticket.script);
                return task;
            }
        }
        waiting.remove(ticket.script);
        return null;
    }

    synchronized void clear() { clearAndCount(); }

    synchronized int clearAndCount() {
        int count = live.size();
        live.clear(); active.clear(); waiting.clear();
        ordinary=0; autoMod=0; harvester=0;
        return count;
    }
}
