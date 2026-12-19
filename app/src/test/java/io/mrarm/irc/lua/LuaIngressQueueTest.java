package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class LuaIngressQueueTest {
    @Test(timeout=2000) public void stalledDiskNeverWaitsOnProducerAndRetriesInOrder(){
        ArrayDeque<Runnable> immediate=new ArrayDeque<>(),retry=new ArrayDeque<>();
        List<Integer> written=new ArrayList<>();
        AtomicBoolean ready=new AtomicBoolean();
        LuaIngressQueue q=new LuaIngressQueue(2,1,(task,delay)->{
            (delay==0?immediate:retry).add(task);return true;
        },error->{throw new AssertionError(error);});
        assertTrue(q.offer(()->{if(!ready.get())return false;written.add(1);return true;},true));
        immediate.remove().run();
        assertTrue(q.offer(()->{written.add(2);return true;},true));
        assertFalse(q.offer(()->{fail("Rejected event ran");return true;},true));
        assertTrue(q.offer(()->{written.add(3);return true;},false));
        while(!immediate.isEmpty())immediate.remove().run();
        assertEquals(3,q.pending());assertEquals(3,q.peak());assertEquals(0,q.controlAvailable());
        assertTrue(written.isEmpty());assertEquals(1,retry.size());
        ready.set(true);retry.remove().run();
        assertEquals(Arrays.asList(1,2,3),written);assertEquals(0,q.pending());
        assertEquals(1,q.controlAvailable());
        assertTrue(q.offer(()->true,true));
    }

    @Test public void pauseParksFailedAdmissionAndResumePreservesFifo(){
        ArrayDeque<Runnable> tasks=new ArrayDeque<>();
        AtomicBoolean ready=new AtomicBoolean();
        List<Integer> written=new ArrayList<>();
        LuaIngressQueue q=new LuaIngressQueue(3,1,(task,delay)->{tasks.add(task);return true;},e->{throw new AssertionError(e);});
        assertTrue(q.offer(()->{if(!ready.get())return false;written.add(1);return true;},true));
        assertTrue(q.offer(()->{written.add(2);return true;},true));
        assertEquals(1,tasks.size());
        tasks.remove().run();q.pauseRetries();
        tasks.remove().run();assertTrue(tasks.isEmpty());assertEquals(2,q.pending());
        ready.set(true);q.resumeRetries();tasks.remove().run();
        assertEquals(Arrays.asList(1,2),written);assertEquals(0,q.pending());
    }

    @Test public void batchFailureKeepsAllPermitsAndRetriesWholePrefix(){
        ArrayDeque<Runnable> tasks=new ArrayDeque<>();
        AtomicBoolean ready=new AtomicBoolean();
        List<Integer> written=new ArrayList<>();
        LuaIngressQueue q=new LuaIngressQueue(3,1,(task,delay)->{tasks.add(task);return true;},e->{throw new AssertionError(e);},
                work->{if(!ready.get())return 0;for(java.util.function.BooleanSupplier item:work)assertTrue(item.getAsBoolean());return work.size();});
        for(int i=1;i<=3;i++){final int value=i;assertTrue(q.offer(()->{written.add(value);return true;},true));}
        tasks.remove().run();assertEquals(3,q.pending());assertTrue(written.isEmpty());
        ready.set(true);tasks.remove().run();assertEquals(Arrays.asList(1,2,3),written);assertEquals(0,q.pending());
    }

    @Test public void productionCoalescingKeepsFifoAndIsNotARetry(){
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<Long> delays=new ArrayList<>();
        List<Integer> written=new ArrayList<>();
        LuaIngressQueue q=new LuaIngressQueue(3,1,(job,delay)->{jobs.add(job);delays.add(delay);return true;},
                e->{throw new AssertionError(e);},work->{
                    for(java.util.function.BooleanSupplier item:work)assertTrue(item.getAsBoolean());
                    return work.size();
                },24);
        assertTrue(q.offer(()->{written.add(1);return true;},true));
        assertTrue(q.offer(()->{written.add(2);return true;},false));
        assertEquals(Collections.singletonList(24L),delays);
        q.pauseRetries();
        jobs.remove().run();
        assertEquals(Arrays.asList(1,2),written);
        assertEquals(0,q.pending());
    }

    @Test public void fixedProductionWindowBatchesObservationsWithoutMovingControlAhead(){
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<Long> delays=new ArrayList<>();
        List<Integer> written=new ArrayList<>();
        List<Integer> sizes=new ArrayList<>();
        LuaIngressQueue q=new LuaIngressQueue(3,1,(job,delay)->{jobs.add(job);delays.add(delay);return true;},
                e->{throw new AssertionError(e);},work->{
                    sizes.add(work.size());
                    for(java.util.function.BooleanSupplier item:work)assertTrue(item.getAsBoolean());
                    return work.size();
                },LuaScriptDispatcher.INGRESS_COALESCE_MS);
        assertTrue(q.offer(()->{written.add(1);return true;},true));
        assertTrue(q.offer(()->{written.add(2);return true;},true));
        assertTrue(q.offer(()->{written.add(3);return true;},false));
        assertEquals(Collections.singletonList(300L),delays);
        jobs.remove().run();
        assertEquals(Arrays.asList(1,2,3),written);
        assertEquals(Collections.singletonList(3),sizes);
        assertEquals(0,q.pending());
        assertEquals(1,q.controlAvailable());
        assertTrue(q.offer(()->true,false));
        assertEquals(Arrays.asList(300L,0L),delays);
    }

    @Test public void storageOnlyFastPathNeverIncludesAnExternalEffect(){
        assertTrue(LuaScriptDispatcher.storageOnly(Arrays.asList("store","key","value","erase","old","1")));
        for(String kind:Arrays.asList("log","journal","send","kick","query","show","unknown"))
            assertFalse(LuaScriptDispatcher.storageOnly(Arrays.asList("store","key","value",kind,"","x")));
        assertFalse(LuaScriptDispatcher.storageOnly(Collections.emptyList()));
        assertFalse(LuaScriptDispatcher.storageOnly(Arrays.asList("store","key")));
    }

    @Test public void rejectedSchedulerReturnsPermit(){
        LuaIngressQueue q=new LuaIngressQueue(1,1,(task,delay)->false,e->{});
        assertFalse(q.offer(()->true,true));assertEquals(0,q.pending());
        assertFalse(q.offer(()->true,false));assertEquals(1,q.controlAvailable());
    }
}
