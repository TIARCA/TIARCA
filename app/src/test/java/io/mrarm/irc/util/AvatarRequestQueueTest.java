package io.mrarm.irc.util;

import android.os.Handler;
import android.os.Looper;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33,application=android.app.Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class AvatarRequestQueueTest {
    @Test public void identicalRequestsRunOnceAndCancelledSubscribersReceiveNothing() throws Exception {
        ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<>());
        CountDownLatch gate=new CountDownLatch(1);
        try {
            executor.submit(()->{try {gate.await();}catch(InterruptedException ignored){}});
            AvatarRequestQueue<String,Integer> queue=new AvatarRequestQueue<>(executor,new Handler(Looper.getMainLooper()));
            AtomicInteger work=new AtomicInteger(),first=new AtomicInteger(),second=new AtomicInteger(),third=new AtomicInteger();
            Runnable cancel=queue.request("same",new Object(),stop->work.incrementAndGet(),first::set);
            queue.request("same",new Object(),stop->work.incrementAndGet(),second::set);
            Object reused=new Object();
            queue.request("same",reused,stop->work.incrementAndGet(),value->fail("stale subscriber"));
            queue.request("same",reused,stop->work.incrementAndGet(),third::set);
            cancel.run();
            assertEquals(1,executor.getQueue().size());
            gate.countDown();
            executor.submit(()->{}).get(5,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1,work.get());assertEquals(0,first.get());
            assertEquals(1,second.get());assertEquals(1,third.get());
        } finally {gate.countDown();executor.shutdownNow();}
    }

    @Test public void runningRequestIsSharedAfterLastViewDetaches() throws Exception {
        ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<>());
        CountDownLatch started=new CountDownLatch(1),gate=new CountDownLatch(1);
        try{
            AvatarRequestQueue<String,Integer> queue=new AvatarRequestQueue<>(executor,new Handler(Looper.getMainLooper()));
            AtomicInteger work=new AtomicInteger(),result=new AtomicInteger();
            Runnable cancel=queue.request("same",new Object(),stop->{
                work.incrementAndGet();started.countDown();
                try{gate.await();}catch(InterruptedException ignored){}
                return 7;
            },value->fail("stale callback"));
            assertTrue(started.await(5,TimeUnit.SECONDS));cancel.run();
            queue.request("same",new Object(),stop->work.incrementAndGet(),result::set);
            gate.countDown();executor.submit(()->{}).get(5,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1,work.get());assertEquals(7,result.get());
        }finally{gate.countDown();executor.shutdownNow();}
    }

    @Test public void lastCancellationRemovesQueuedWork() throws Exception {
        ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<>());
        CountDownLatch gate=new CountDownLatch(1);
        try {
            executor.submit(()->{try {gate.await();}catch(InterruptedException ignored){}});
            AvatarRequestQueue<String,Integer> queue=new AvatarRequestQueue<>(executor,new Handler(Looper.getMainLooper()));
            AtomicInteger work=new AtomicInteger();
            Runnable cancel=queue.request("obsolete",new Object(),stop->work.incrementAndGet(),value->fail("cancelled callback"));
            cancel.run();
            assertTrue(executor.getQueue().isEmpty());
            gate.countDown();executor.submit(()->{}).get(5,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();assertEquals(0,work.get());
        } finally {gate.countDown();executor.shutdownNow();}
    }
}
