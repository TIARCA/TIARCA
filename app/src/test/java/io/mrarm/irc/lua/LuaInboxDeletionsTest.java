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
}
