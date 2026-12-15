package io.mrarm.irc.lua;

import java.util.ArrayDeque;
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
    private final ArrayDeque<BooleanSupplier> queue=new ArrayDeque<>();
    private final AtomicInteger pending=new AtomicInteger(),peak=new AtomicInteger();

    LuaIngressQueue(int dataLimit,int controlLimit,BiFunction<Runnable,Long,Boolean> schedule,
                    Consumer<RuntimeException> failure){
        data=new Semaphore(dataLimit);control=new Semaphore(controlLimit);
        this.schedule=schedule;this.failure=failure;
    }

    int pending(){return pending.get();}
    int peak(){return peak.get();}
    int controlAvailable(){return control.availablePermits();}

    boolean offer(BooleanSupplier work,boolean background){
        Semaphore permits=background?data:control;
        if(!permits.tryAcquire())return false;
        peak.accumulateAndGet(pending.incrementAndGet(),Math::max);
        if(schedule.apply(()->{
            queue.add(()->{
                if(!work.getAsBoolean())return false;
                permits.release();return true;
            });
            if(queue.size()==1)drain();
        },0L))return true;
        pending.decrementAndGet();permits.release();return false;
    }

    private void drain(){
        for(int i=0;i<128&&!queue.isEmpty();i++){
            try{
                if(!queue.peek().getAsBoolean()){schedule.apply(this::drain,1000L);return;}
            }catch(RuntimeException error){
                failure.accept(error);schedule.apply(this::drain,1000L);return;
            }
            queue.remove();pending.decrementAndGet();
        }
        if(!queue.isEmpty())schedule.apply(this::drain,0L);
    }
}
