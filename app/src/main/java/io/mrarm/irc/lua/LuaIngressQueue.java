package io.mrarm.irc.lua;

import java.util.*;
import java.util.function.Function;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/** Bounded asynchronous admission. A false result is an explicit rejection;
 * accepted work stays FIFO until durable admission succeeds on the writer. */
final class LuaIngressQueue {
    private final Semaphore data,control;
    private final BiFunction<Runnable,Long,Boolean> schedule;
    private final Consumer<RuntimeException> failure;
    private static final class Entry {
        final BooleanSupplier work;final Semaphore permits;
        Entry(BooleanSupplier work,Semaphore permits){this.work=work;this.permits=permits;}
    }
    private final ArrayDeque<Entry> queue=new ArrayDeque<>();
    private final Function<List<BooleanSupplier>,Integer> batch;
    private final AtomicInteger pending=new AtomicInteger(),peak=new AtomicInteger();
    private boolean scheduled,paused;
    private final long dataCoalesceMs;
    synchronized void pauseRetries(){paused=true;}
    synchronized void resumeRetries(){
        paused=false;
        if(!scheduled&&!queue.isEmpty())scheduleDrain(0,false);
    }
    private synchronized boolean scheduleDrain(long delay,boolean retry){
        if(scheduled)return true;
        scheduled=true;
        if(schedule.apply(()->{
            synchronized(this){if(retry&&paused){scheduled=false;return;}}
            drain();
        },delay))return true;
        scheduled=false;return false;
    }

    LuaIngressQueue(int dataLimit,int controlLimit,BiFunction<Runnable,Long,Boolean> schedule,
                    Consumer<RuntimeException> failure){
        this(dataLimit,controlLimit,schedule,failure,work->{
            int n=0;for(BooleanSupplier item:work){
                try{if(!item.getAsBoolean())break;n++;}catch(RuntimeException error){failure.accept(error);break;}
            }return n;
        });
    }
    LuaIngressQueue(int dataLimit,int controlLimit,BiFunction<Runnable,Long,Boolean> schedule,
                    Consumer<RuntimeException> failure,Function<List<BooleanSupplier>,Integer> batch){
        this(dataLimit,controlLimit,schedule,failure,batch,0);
    }

    LuaIngressQueue(int dataLimit,int controlLimit,BiFunction<Runnable,Long,Boolean> schedule,
                    Consumer<RuntimeException> failure,Function<List<BooleanSupplier>,Integer> batch,long dataCoalesceMs){
        if(dataCoalesceMs<0)throw new IllegalArgumentException("Negative coalescing interval");
        this.dataCoalesceMs=dataCoalesceMs;
        data=new Semaphore(dataLimit);control=new Semaphore(controlLimit);
        this.schedule=schedule;this.failure=failure;this.batch=batch;
    }

    int pending(){return pending.get();}
    int peak(){return peak.get();}
    int controlAvailable(){return control.availablePermits();}

    boolean offer(BooleanSupplier work,boolean background){
        Semaphore permits=background?data:control;
        if(!permits.tryAcquire())return false;
        peak.accumulateAndGet(pending.incrementAndGet(),Math::max);
        synchronized(this){
            boolean idle=queue.isEmpty();
            queue.add(new Entry(work,permits));
            if(scheduled||(!idle&&paused)||scheduleDrain(background?dataCoalesceMs:0,false))return true;
            queue.removeLast();pending.decrementAndGet();permits.release();return false;
        }
    }

    private void drain(){
        List<BooleanSupplier> work=new ArrayList<>(32);
        synchronized(this){
            for(Entry item:queue){work.add(item.work);if(work.size()==32)break;}
        }
        int done=0;
        try{done=batch.apply(work);}catch(RuntimeException error){failure.accept(error);}
        synchronized(this){
            for(int i=0;i<done;i++){queue.remove().permits.release();pending.decrementAndGet();}
            scheduled=false;
            if(!queue.isEmpty()&&(done==work.size()||!paused))scheduleDrain(done==work.size()?0:1000,done!=work.size());
        }
    }
}
