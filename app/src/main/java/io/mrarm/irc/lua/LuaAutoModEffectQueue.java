package io.mrarm.irc.lua;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Two ordered lanes per network. A decision and all its effects stay in the
 * same lane; standalone warnings cannot occupy the sanction lane. */
final class LuaAutoModEffectQueue<T> {
    static final class Entry<T> {
        final String server;
        final boolean sanction;
        final T effect;
        Entry(String server,boolean sanction,T effect) {
            this.server=server;this.sanction=sanction;this.effect=effect;
        }
    }

    private final Map<String,ArrayDeque<Entry<T>>> warnings=new HashMap<>();
    private final Map<String,ArrayDeque<Entry<T>>> sanctions=new HashMap<>();
    private long size,peak;

    private Map<String,ArrayDeque<Entry<T>>> lane(boolean sanction) {
        return sanction?sanctions:warnings;
    }

    synchronized Entry<T> offer(String server,T effect) {
        return offerBatch(server,false,java.util.Collections.singletonList(effect));
    }

    synchronized Entry<T> offerBatch(String server,boolean sanction,List<T> effects) {
        if(effects.isEmpty())return null;
        ArrayDeque<Entry<T>> q=lane(sanction).computeIfAbsent(server,k->new ArrayDeque<>());
        boolean empty=q.isEmpty();
        for(T effect:effects) {
            q.addLast(new Entry<>(server,sanction,effect));
            peak=Math.max(peak,++size);
        }
        return empty?q.peekFirst():null;
    }

    synchronized Entry<T> sanctionHead(String server) {
        ArrayDeque<Entry<T>> q=sanctions.get(server);
        return q==null?null:q.peekFirst();
    }

    synchronized boolean isHead(Entry<T> entry) {
        ArrayDeque<Entry<T>> q=lane(entry.sanction).get(entry.server);
        return q!=null&&q.peekFirst()==entry;
    }

    synchronized Entry<T> complete(Entry<T> entry) {
        if(!isHead(entry))return null;
        Map<String,ArrayDeque<Entry<T>>> lane=lane(entry.sanction);
        ArrayDeque<Entry<T>> q=lane.get(entry.server);
        q.removeFirst();size--;
        if(q.isEmpty()) {lane.remove(entry.server);return null;}
        return q.peekFirst();
    }

    synchronized long clearServer(String server) {
        long removed=0;
        for(boolean sanction:new boolean[]{false,true}) {
            ArrayDeque<Entry<T>> q=lane(sanction).remove(server);
            if(q!=null)removed+=q.size();
        }
        size-=removed;
        return removed;
    }

    synchronized long clear() {
        long removed=size;
        warnings.clear();sanctions.clear();size=0;
        return removed;
    }

    synchronized long size(){return size;}
    synchronized long peak(){return peak;}
    synchronized int pendingCount(String server) {
        return pendingCount(server,false)+pendingCount(server,true);
    }
    synchronized int pendingCount(String server,boolean sanction) {
        ArrayDeque<Entry<T>> q=lane(sanction).get(server);
        return q==null?0:q.size();
    }
}
