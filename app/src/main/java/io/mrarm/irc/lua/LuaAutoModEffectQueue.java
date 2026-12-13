package io.mrarm.irc.lua;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** Ordered automatic effects. Only the head of each network may be scheduled.
 * No capacity rejection; invalidation is explicit and invalidates old callbacks. */
final class LuaAutoModEffectQueue<T> {
    static final class Entry<T> {
        final String server;
        final T effect;
        Entry(String server,T effect) { this.server=server;this.effect=effect; }
    }

    private final Map<String,ArrayDeque<Entry<T>>> queues=new HashMap<>();
    private long size,peak;

    synchronized Entry<T> offer(String server,T effect) {
        ArrayDeque<Entry<T>> q=queues.computeIfAbsent(server,k->new ArrayDeque<>());
        Entry<T> entry=new Entry<>(server,effect);
        q.addLast(entry);
        peak=Math.max(peak,++size);
        return q.size()==1?entry:null;
    }

    synchronized boolean isHead(Entry<T> entry) {
        ArrayDeque<Entry<T>> q=queues.get(entry.server);
        return q!=null&&q.peekFirst()==entry;
    }

    synchronized Entry<T> complete(Entry<T> entry) {
        if(!isHead(entry))return null;
        ArrayDeque<Entry<T>> q=queues.get(entry.server);
        q.removeFirst();size--;
        if(q.isEmpty()) {queues.remove(entry.server);return null;}
        return q.peekFirst();
    }

    synchronized long clearServer(String server) {
        ArrayDeque<Entry<T>> q=queues.remove(server);
        if(q==null)return 0;
        size-=q.size();
        return q.size();
    }

    synchronized long clear() {
        long removed=size;
        queues.clear();size=0;
        return removed;
    }

    synchronized long size(){return size;}
    synchronized long peak(){return peak;}
    synchronized int pendingCount(String server) {
        ArrayDeque<Entry<T>> q=queues.get(server);
        return q==null?0:q.size();
    }
}
