package io.mrarm.irc.lua;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** One FIFO per script; bound materialized ordinary work, not reservations. */
final class LuaDispatchSlots {
    static final class Ticket {
        final String script;
        final boolean autoMod,harvester;
        Runnable task;
        boolean started;
        long inboxId;
        String inboxSource;
        boolean preserveInbox;
        LuaInboxBatch inboxBatch;

        Ticket(String script,boolean autoMod,boolean harvester){
            this.script=script;this.autoMod=autoMod;this.harvester=harvester;
        }
        boolean ordinary(){return !autoMod&&!harvester;}
        Runnable take(){Runnable result=task;task=null;return result;}
    }

    private final int capacity;
    private int ordinary,ordinaryPeak,running,autoMod,autoModPeak,harvester,harvesterPeak;
    private final Set<Ticket> live=new HashSet<>();
    private final Map<String,ArrayDeque<Ticket>> scripts=new HashMap<>();
    private final ArrayDeque<Ticket> ready=new ArrayDeque<>();

    LuaDispatchSlots(int capacity){this.capacity=capacity;}

    synchronized Ticket reserve(String script,boolean autoMod,boolean harvester){
        if(autoMod&&harvester)throw new IllegalArgumentException("Conflicting queue classes");
        Ticket ticket=new Ticket(script,autoMod,harvester);
        live.add(ticket);
        if(autoMod)autoModPeak=Math.max(autoModPeak,++this.autoMod);
        else if(harvester)harvesterPeak=Math.max(harvesterPeak,++this.harvester);
        else ordinaryPeak=Math.max(ordinaryPeak,++ordinary);
        return ticket;
    }

    synchronized int ordinarySize(){return ordinary;}
    synchronized int ordinaryPeak(){return ordinaryPeak;}
    synchronized int autoModSize(){return autoMod;}
    synchronized int autoModPeak(){return autoModPeak;}
    synchronized int harvesterSize(){return harvester;}
    synchronized int harvesterPeak(){return harvesterPeak;}
    synchronized boolean valid(Ticket ticket){return live.contains(ticket);}
    synchronized int size(){return live.size();}

    synchronized Runnable submit(Ticket ticket,Runnable task){
        if(!live.contains(ticket))return null;
        ticket.task=task;
        ArrayDeque<Ticket> queue=scripts.computeIfAbsent(ticket.script,k->new ArrayDeque<>());
        queue.add(ticket);
        return queue.peek()==ticket?admit(ticket):null;
    }

    private Runnable admit(Ticket ticket){
        if(!ticket.ordinary())return ticket.take();
        if(running>=capacity||!ready.isEmpty()){
            ready.add(ticket);return null;
        }
        return start(ticket);
    }

    private Runnable start(Ticket ticket){
        running++;ticket.started=true;
        return ticket.take();
    }

    /** Replace a disk range's active ticket without allowing later commands through. */
    synchronized Ticket continueInbox(Ticket old){
        ArrayDeque<Ticket> queue=scripts.get(old.script);
        if(!old.autoMod||queue==null||queue.peek()!=old)return null;
        Ticket next=new Ticket(old.script,true,false);
        live.remove(old);live.add(next);
        queue.removeFirst();queue.addFirst(next);
        return next;
    }

    synchronized Runnable finish(Ticket ticket){
        if(!live.remove(ticket))return null;
        if(ticket.autoMod)autoMod--;
        else if(ticket.harvester)harvester--;
        else {
            ordinary--;
            if(ticket.started)running--;
            else ready.remove(ticket);
        }
        Runnable next=null;
        ArrayDeque<Ticket> queue=scripts.get(ticket.script);
        if(queue!=null){
            boolean head=queue.peek()==ticket;
            if(head)queue.removeFirst();else queue.remove(ticket);
            if(queue.isEmpty())scripts.remove(ticket.script);
            else if(head)next=admit(queue.peek());
        }
        ticket.task=null;
        if(running>=capacity||ready.isEmpty())return next;
        Runnable waiting=start(ready.removeFirst());
        if(next==null)return waiting;
        Runnable first=next;
        return ()->{first.run();waiting.run();};
    }

    synchronized void clear(){clearAndCount();}

    synchronized int clearAndCount(){
        int count=live.size();
        live.clear();scripts.clear();ready.clear();
        ordinary=running=autoMod=harvester=0;
        return count;
    }
}
