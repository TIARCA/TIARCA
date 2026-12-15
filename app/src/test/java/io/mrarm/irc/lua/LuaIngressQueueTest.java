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

    @Test public void rejectedSchedulerReturnsPermit(){
        LuaIngressQueue q=new LuaIngressQueue(1,1,(task,delay)->false,e->{});
        assertFalse(q.offer(()->true,true));assertEquals(0,q.pending());
        assertFalse(q.offer(()->true,false));assertEquals(1,q.controlAvailable());
    }
}
