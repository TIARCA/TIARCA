package io.mrarm.irc.lua;

import org.junit.Test;
import static org.junit.Assert.*;

public class LuaInboxDeletionsTest {
    @Test public void retriesKeepEntriesUntilConfirmedAndSeparateOutcomes() {
        LuaInboxDeletions queue=new LuaInboxDeletions();
        queue.add(1,"mod","session:1",true);
        queue.add(2,"mod","session:2",true);
        queue.add(3,"other","session:3",false);
        queue.add(1,"mod","session:1",true);
        assertEquals(2,queue.snapshot(true).size());
        assertEquals(1,queue.snapshot(false).size());
        // A failed removal changes nothing; a later successful retry removes only its rows.
        assertEquals(1,queue.snapshot(true).get(0).id);
        queue.remove(1);
        assertEquals(2,queue.snapshot(true).get(0).id);
        assertEquals(3,queue.snapshot(false).get(0).id);
        queue.remove(2);
        assertTrue(queue.snapshot(true).isEmpty());
        assertEquals(1,queue.snapshot(false).size());
    }

    @Test public void queuedDeletionSurvivesInvalidationOfItsTicket() {
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaDispatchSlots.Ticket ticket=slots.reserve("mod",7,"session:7");
        LuaInboxDeletions queue=new LuaInboxDeletions();
        queue.add(ticket.inboxId,ticket.script,ticket.inboxSource,true);
        slots.clearAndCount();
        assertFalse(slots.valid(ticket));
        assertTrue(queue.hasScript("mod"));
        assertFalse(queue.hasScript("other"));
        assertEquals(7,queue.snapshot(true).get(0).id);
        assertEquals("session:7",queue.snapshot(true).get(0).source);
        queue.remove(7);
        assertFalse(queue.hasScript("mod"));
        assertTrue(queue.snapshot(true).isEmpty());
    }

    @Test public void bookkeepingFailureRetainsDeletionForRetry() {
        LuaInboxDeletions queue=new LuaInboxDeletions();
        queue.add(7,"mod","session:7",true);
        LuaInboxDeletions.Entry entry=queue.snapshot(true).get(0);
        try {
            queue.finish(entry,()->{throw new IllegalStateException("bookkeeping failed");});
            fail("Expected failure");
        } catch(IllegalStateException expected) { }
        assertTrue(queue.hasScript("mod"));
        assertSame(entry,queue.snapshot(true).get(0));
        assertTrue(queue.finish(entry,()->true));
        assertFalse(queue.hasScript("mod"));
    }

    @Test public void persistentFailureBacksOffAndSuccessResetsDelay() {
        LuaInboxDeletions queue=new LuaInboxDeletions();
        long[] expected={1000,2000,4000,8000,16000,30000,30000};
        for(long delay:expected)assertEquals(delay,queue.nextRetryDelayMs());
        queue.resetRetryDelay();
        assertEquals(1000L,queue.nextRetryDelayMs());
    }

    @Test public void conflictingReuseOfAnIdIsRejected() {
        LuaInboxDeletions queue=new LuaInboxDeletions();
        queue.add(1,"mod","session:1",true);
        try {
            queue.add(1,"mod","session:2",true);
            fail("A pending id must retain its original identity");
        } catch(IllegalStateException expected) { }
        assertEquals("session:1",queue.snapshot(true).get(0).source);
    }
    @Test public void delayedStaleReplyCannotReplaceCurrentReplyAfterReset() {
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaInboxDeletions queue=new LuaInboxDeletions();
        LuaInboxDeletions.Waiters waiters=new LuaInboxDeletions.Waiters();
        LuaDispatchSlots.Ticket old=slots.reserve("mod",7,"session:7");
        queue.add(7,"mod","session:7",true);
        int[] delivered={0};
        assertTrue(waiters.offer("mod",()->slots.valid(old),()->delivered[0]=1));
        slots.clearAndCount();
        LuaDispatchSlots.Ticket current=slots.reserve("mod",8,"session:8");
        assertTrue(waiters.offer("mod",()->slots.valid(current),()->delivered[0]=2));
        // A late reply from the old sandbox cannot displace the new one.
        assertFalse(waiters.offer("mod",()->slots.valid(old),()->delivered[0]=3));
        assertTrue(queue.hasScript("mod"));
        LuaInboxDeletions.Entry deletion=queue.snapshot(true).get(0);
        queue.finish(deletion,()->true);
        assertFalse(queue.hasScript("mod"));
        waiters.remove("mod").run();
        assertEquals(2,delivered[0]);
        assertNull(waiters.remove("mod"));
    }

    @Test public void duplicateValidReplyDoesNotOverwriteFirst() {
        LuaInboxDeletions.Waiters waiters=new LuaInboxDeletions.Waiters();
        int[] delivered={0};
        assertTrue(waiters.offer("mod",()->true,()->delivered[0]=1));
        assertTrue(waiters.offer("mod",()->true,()->delivered[0]=2));
        waiters.remove("mod").run();
        assertEquals(1,delivered[0]);
    }

    @Test public void waitersRemainIndependentAndClearOnStop() {
        LuaInboxDeletions.Waiters waiters=new LuaInboxDeletions.Waiters();
        int[] delivered={0};
        waiters.offer("a",()->true,()->delivered[0]=1);
        waiters.offer("b",()->true,()->delivered[0]=2);
        waiters.remove("a").run();
        assertEquals(1,delivered[0]);
        waiters.clear();
        assertNull(waiters.remove("b"));
    }

    @Test public void onlyPassiveSampleProtocolMayCrossDeletionBarrier() {
        java.util.List<String> passive=java.util.Arrays.asList("store",LuaAutoModSamples.REQUEST,"!sample");
        java.util.List<String> decision=java.util.Arrays.asList("store",LuaAutoModSamples.REQUEST,"?sample");
        java.util.List<String> done=java.util.Arrays.asList("store",LuaAutoModSamples.DONE,"0,0");
        assertTrue(LuaInboxDeletions.passiveSampleReply(true,false,"mod","mod","OK",passive));
        assertTrue(LuaInboxDeletions.passiveSampleReply(true,true,"mod","mod","OK",done));
        assertFalse(LuaInboxDeletions.passiveSampleReply(true,false,"mod","mod","OK",decision));
        assertFalse(LuaInboxDeletions.passiveSampleReply(true,false,"mod","mod","OK",done));
        assertFalse(LuaInboxDeletions.passiveSampleReply(true,true,"mod","mod","OK",passive));
        assertFalse(LuaInboxDeletions.passiveSampleReply(false,false,"mod","mod","OK",passive));
        assertFalse(LuaInboxDeletions.passiveSampleReply(true,false,"mod","other","OK",passive));
        assertFalse(LuaInboxDeletions.passiveSampleReply(true,false,"mod","mod","ERROR",passive));
        assertFalse(LuaInboxDeletions.passiveSampleReply(true,true,"mod","mod","OK",
                java.util.Arrays.asList("kick","#room","nick")));
    }

    @Test public void batchingStopsForUncommittedRowsButNotOtherScripts() {
        LuaInboxDeletions queue=new LuaInboxDeletions();
        for(int i=1;i<=8;i++)queue.add(i,"mod","s:"+i,true);
        queue.add(9,"other","x:1",false);
        assertEquals(8,queue.snapshot(true).size());
        assertTrue(queue.onlyCommitted("mod"));
        assertFalse(queue.onlyCommitted("other"));
        queue.add(10,"mod","s:10",false);
        assertFalse(queue.onlyCommitted("mod"));
    }

}
