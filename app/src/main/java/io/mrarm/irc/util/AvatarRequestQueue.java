package io.mrarm.irc.util;

import android.os.Handler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.BooleanSupplier;

/** Main-thread subscriptions for cancellable, coalesced background avatar work.
 * The worker never owns view callbacks. Cancellation drops queued work and
 * releases its subscribers; a running task cannot deliver an obsolete result. */
final class AvatarRequestQueue<K,V> {
    private static final class Pending<V> {
        final Map<Object,Consumer<V>> subscribers=new IdentityHashMap<>();
        Future<?> task;
        volatile boolean cancelled;
    }
    private final Map<K,Pending<V>> pending=new HashMap<>();
    private final ThreadPoolExecutor executor;
    private final Handler main;

    AvatarRequestQueue(ThreadPoolExecutor executor,Handler main) {
        this.executor=executor;this.main=main;
    }

    Runnable request(K key,Object subscriber,Function<BooleanSupplier,V> work,Consumer<V> callback) {
        Pending<V> existing=pending.get(key);
        if(existing==null) {
            existing=new Pending<>();
            Pending<V> job=existing;
            pending.put(key,job);
            job.task=executor.submit(()->{
                if(job.cancelled)return;
                V value;
                try {value=work.apply(()->job.cancelled);}
                catch(RuntimeException failure){value=null;}
                V resolved=value;
                main.post(()->{
                    if(pending.get(key)!=job)return;
                    pending.remove(key);
                    ArrayList<Consumer<V>> callbacks=new ArrayList<>(job.subscribers.values());
                    job.subscribers.clear();
                    for(Consumer<V> consumer:callbacks)consumer.accept(resolved);
                });
            });
        }
        Pending<V> job=existing;
        job.subscribers.put(subscriber,callback);
        return ()->{
            if(pending.get(key)==job&&job.subscribers.get(subscriber)==callback)cancel(key,subscriber);
        };
    }

    void cancel(K key,Object subscriber) {
        Pending<V> job=pending.get(key);
        if(job==null)return;
        job.subscribers.remove(subscriber);
        if(!job.subscribers.isEmpty())return;
        pending.remove(key);
        job.cancelled=true;
        job.task.cancel(false);
        executor.remove((Runnable)job.task);
    }
}
