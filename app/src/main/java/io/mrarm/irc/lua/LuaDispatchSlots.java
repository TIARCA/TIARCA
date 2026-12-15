package io.mrarm.irc.lua;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** One active callback per installed script, including disk batches. */
final class LuaDispatchSlots {
    static final class Ticket {
        final String script;
        final boolean autoMod,harvester;
        final int epoch;
        boolean done;
        Runnable task;
        long inboxId;
        String inboxSource;
        boolean preserveInbox;
        LuaInboxBatch inboxBatch;

        Ticket(String script,boolean autoMod,boolean harvester,int epoch){
            this.script=script;this.autoMod=autoMod;this.harvester=harvester;this.epoch=epoch;
        }
        Runnable take(){Runnable result=task;task=null;return result;}
    }

    private int epoch,ordinary,ordinaryPeak,autoMod,autoModPeak,harvester,harvesterPeak;
    private final Map<String,ArrayDeque<Ticket>> scripts=new HashMap<>();

    synchronized Ticket reserve(String script,boolean autoMod,boolean harvester){
        if(autoMod&&harvester)throw new IllegalArgumentException("Conflicting queue classes");
        if(autoMod)autoModPeak=Math.max(autoModPeak,++this.autoMod);
        else if(harvester)harvesterPeak=Math.max(harvesterPeak,++this.harvester);
        else ordinaryPeak=Math.max(ordinaryPeak,++ordinary);
        return new Ticket(script,autoMod,harvester,epoch);
    }

    synchronized int ordinarySize(){return ordinary;}
    synchronized int ordinaryPeak(){return ordinaryPeak;}
    synchronized int autoModSize(){return autoMod;}
    synchronized int autoModPeak(){return autoModPeak;}
    synchronized int harvesterSize(){return harvester;}
    synchronized int harvesterPeak(){return harvesterPeak;}
    synchronized boolean valid(Ticket ticket){return ticket.epoch==epoch&&!ticket.done;}
    synchronized int size(){return ordinary+autoMod+harvester;}

    synchronized Runnable submit(Ticket ticket,Runnable task){
        if(!valid(ticket))return null;
        ticket.task=task;
        ArrayDeque<Ticket> queue=scripts.computeIfAbsent(ticket.script,k->new ArrayDeque<>());
        queue.add(ticket);
        return queue.peek()==ticket?ticket.take():null;
    }

    synchronized Ticket continueInbox(Ticket old){
        ArrayDeque<Ticket> queue=scripts.get(old.script);
        if(queue==null||queue.peek()!=old||!valid(old))return null;
        Ticket next=new Ticket(old.script,old.autoMod,old.harvester,epoch);
        old.done=true;queue.removeFirst();queue.addFirst(next);
        return next;
    }

    synchronized Runnable finish(Ticket ticket){
        if(!valid(ticket))return null;
        ticket.done=true;ticket.task=null;
        if(ticket.autoMod)autoMod--;
        else if(ticket.harvester)harvester--;
        else ordinary--;
        ArrayDeque<Ticket> queue=scripts.get(ticket.script);
        if(queue==null)return null;
        boolean head=queue.peek()==ticket;
        queue.remove(ticket);
        if(queue.isEmpty()){scripts.remove(ticket.script);return null;}
        return head?queue.peek().take():null;
    }

    synchronized void clear(){clearAndCount();}

    synchronized int clearAndCount(){
        int count=size();
        epoch++;scripts.clear();
        ordinary=autoMod=harvester=0;
        return count;
    }
}
