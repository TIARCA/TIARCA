package io.mrarm.irc.lua;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** One weak reference per observed transport membership, not per queued message.
 * Membership objects are opaque plain Objects owned by IrcIdentityCache.
 * A collected token is never reconstructed from a nickname or database row. */
final class LuaInboxMembership {
    private static final class Ref extends WeakReference<Object> {
        final long id;
        Ref(Object token,long id,ReferenceQueue<Object> queue){super(token,queue);this.id=id;}
    }
    private final Map<Object,Long> ids=new WeakHashMap<>();
    private final Map<Long,Ref> tokens=new HashMap<>();
    private final ReferenceQueue<Object> retired=new ReferenceQueue<>();
    private long next;
    void prune() {
        Ref ref;
        while((ref=(Ref)retired.poll())!=null)tokens.remove(ref.id,ref);
        ids.size(); // expunge weak keys
    }
    long id(Object token) {
        prune();
        if(token==null)return 0;
        Long existing=ids.get(token);
        if(existing!=null)return existing;
        long id=++next;
        ids.put(token,id);tokens.put(id,new Ref(token,id,retired));
        return id;
    }
    Object token(long id) {
        prune();
        Ref ref=tokens.get(id);
        return ref==null?null:ref.get();
    }
    int size(){prune();return tokens.size();}
}
