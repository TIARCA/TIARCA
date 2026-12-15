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
    private boolean scheduled,paused;
    synchronized void pauseRetries(){paused=true;}
    synchronized void resumeRetries(){
        paused=false;
        if(!scheduled&&!queue.isEmpty())scheduleDrain(0);
    }
    private synchronized boolean scheduleDrain(long delay){
        if(scheduled)return true;
        scheduled=true;
        if(schedule.apply(()->{
            synchronized(this){if(delay>0&&paused){scheduled=false;return;}}
            drain();
        },delay))return true;
        scheduled=false;return false;
    }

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
        synchronized(this){
            boolean idle=queue.isEmpty();
            queue.add(()->{if(!work.getAsBoolean())return false;permits.release();return true;});
            if(scheduled||(!idle&&paused)||scheduleDrain(0))return true;
            queue.removeLast();pending.decrementAndGet();permits.release();return false;
        }
    }

    private void drain(){
        for(int i=0;i<128;i++){
            BooleanSupplier work;
            synchronized(this){
                if(queue.isEmpty()){scheduled=false;return;}
                work=queue.peek();
            }
            boolean done=false;
            try{done=work.getAsBoolean();}catch(RuntimeException error){failure.accept(error);}
            synchronized(this){
                if(!done){scheduled=false;if(!paused)scheduleDrain(1000L);return;}
                queue.remove();pending.decrementAndGet();
            }
        }
        synchronized(this){scheduled=false;if(!queue.isEmpty())scheduleDrain(0);}
    }
}
