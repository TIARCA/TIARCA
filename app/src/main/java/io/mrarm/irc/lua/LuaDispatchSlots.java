package io.mrarm.irc.lua;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Raw reservations wait; only active ordinary work is bounded. */
final class LuaDispatchSlots {
    static final class Ticket {
        final String script, server;
        final boolean serial, autoMod, harvester;
        Runnable task;
        boolean started;
        boolean ordinary(){return !autoMod&&!harvester;}
        long inboxId;
        String inboxSource;
        boolean preserveInbox;
        LuaInboxBatch inboxBatch;
        Ticket(String script, String server, boolean serial, boolean autoMod, boolean harvester) {
            this.script=script;this.server=server;this.serial=serial;
            this.autoMod=autoMod;this.harvester=harvester;
        }
    }

    private final int capacity;
    private int ordinary, runningOrdinary, autoMod, autoModPeak, harvester, harvesterPeak;
    private final ArrayDeque<Ticket> readyOrdinary=new ArrayDeque<>();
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
        if(ticket.serial){
            if(active.containsKey(ticket.script)){
                ticket.task=task;
                waiting.computeIfAbsent(ticket.script,ignored->new ArrayDeque<>()).add(ticket);
                return null;
            }
            active.put(ticket.script,ticket);
        }
        return admit(ticket,task);
    }

    private Runnable admit(Ticket ticket,Runnable task){
        if(!ticket.ordinary())return task;
        if(runningOrdinary<capacity&&readyOrdinary.isEmpty()){
            ticket.started=true;runningOrdinary++;
            return task;
        }
        ticket.task=task;readyOrdinary.add(ticket);
        return null;
    }

    private Runnable nextOrdinary(){
        if(runningOrdinary>=capacity||readyOrdinary.isEmpty())return null;
        Ticket next=readyOrdinary.removeFirst();
        next.started=true;runningOrdinary++;
        Runnable task=next.task;next.task=null;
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
        if(!live.remove(ticket))return null;
        if(ticket.autoMod)autoMod--;
        else if(ticket.harvester)harvester--;
        else {
            ordinary--;
            if(ticket.started)runningOrdinary--;
            else readyOrdinary.remove(ticket);
        }
        Runnable next=null;
        if(ticket.serial){
            ArrayDeque<Ticket> queue=waiting.get(ticket.script);
            if(active.get(ticket.script)==ticket){
                active.remove(ticket.script);
                if(queue!=null&&!queue.isEmpty()){
                    Ticket head=queue.removeFirst();
                    active.put(ticket.script,head);
                    Runnable task=head.task;head.task=null;
                    next=admit(head,task);
                }
            }else if(queue!=null)queue.remove(ticket);
            if(queue!=null&&queue.isEmpty())waiting.remove(ticket.script);
        }
        ticket.task=null;
        Runnable ready=nextOrdinary();
        if(next==null)return ready;
        if(ready==null)return next;
        Runnable first=next;
        return ()->{first.run();ready.run();};
    }

    synchronized void clear() { clearAndCount(); }

    synchronized int clearAndCount() {
        int count = live.size();
        live.clear(); active.clear(); waiting.clear();
        readyOrdinary.clear();
        ordinary=runningOrdinary=autoMod=harvester=0;
        return count;
    }
}
