package io.mrarm.irc.lua;

import java.util.HashMap;
import java.util.Map;

/** Waiting events live on disk; one ticket owns each active callback. */
final class LuaDispatchSlots {
    private static final int RUN_LIMIT=8;
    static final class Ticket {
        final String script,inboxSource;
        final long inboxId;
        final int remaining;
        boolean preserveInbox,committed,removed,recoverable;
        String server;
        long generation;
        Ticket(String script,long id,String source,int remaining){
            this.script=script;inboxId=id;inboxSource=source;this.remaining=remaining;
        }
    }

    private int peak;
    private final Map<String,Ticket> active=new HashMap<>();
    synchronized Ticket reserve(String script,long id,String source){
        if(active.containsKey(script))return null;
        Ticket t=new Ticket(script,id,source,RUN_LIMIT);
        active.put(script,t);peak=Math.max(peak,active.size());return t;
    }
    /** Caller must retire the previous inbox receipt before advancing. */
    synchronized Ticket advance(Ticket previous,long id,String source){
        if(!valid(previous)||!previous.committed||!previous.removed||previous.preserveInbox||previous.remaining<=1)return null;
        Ticket next=new Ticket(previous.script,id,source,previous.remaining-1);
        active.put(previous.script,next);
        return next;
    }
    /** Only callers with an acknowledged decision may leave its row for deletion. */
    synchronized Ticket advanceLogical(Ticket previous,long id,String source,boolean acknowledged){
        if(!acknowledged||!valid(previous)||!previous.committed||previous.removed||
                previous.preserveInbox||previous.remaining<=1||id==previous.inboxId)return null;
        Ticket next=new Ticket(previous.script,id,source,previous.remaining-1);
        active.put(previous.script,next);
        return next;
    }
    synchronized boolean valid(Ticket t){return t!=null&&active.get(t.script)==t;}
    synchronized boolean busy(String script){return active.containsKey(script);}
    synchronized int size(){return active.size();}
    synchronized int peak(){return peak;}
    synchronized void finish(Ticket t){if(valid(t))active.remove(t.script);}
    synchronized int clearAndCount(){
        int n=active.size();active.clear();return n;
    }
}
