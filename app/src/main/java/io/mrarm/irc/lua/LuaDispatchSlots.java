package io.mrarm.irc.lua;

import java.util.HashMap;
import java.util.Map;

/** Waiting events live on disk; one ticket owns each active callback. */
final class LuaDispatchSlots {
    static final class Ticket {
        final String script,inboxSource;
        final long inboxId;
        boolean preserveInbox,committed,removed,recoverable;
        String server;
        long generation;
        Ticket(String script,long id,String source){
            this.script=script;inboxId=id;inboxSource=source;
        }
    }

    private int peak;
    private final Map<String,Ticket> active=new HashMap<>();
    synchronized Ticket reserve(String script,long id,String source){
        if(active.containsKey(script))return null;
        Ticket t=new Ticket(script,id,source);
        active.put(script,t);peak=Math.max(peak,active.size());return t;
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
