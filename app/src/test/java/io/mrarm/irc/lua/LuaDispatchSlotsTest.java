package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import static org.junit.Assert.*;

public class LuaDispatchSlotsTest {
    @Test public void storageEventsWaitAcrossNetworksButOtherScriptsProceed() {
        LuaDispatchSlots slots = new LuaDispatchSlots(4);
        ArrayList<String> events = new ArrayList<>();
        LuaDispatchSlots.Ticket a = slots.reserve("mod",false,false);
        LuaDispatchSlots.Ticket b = slots.reserve("mod",false,false);
        LuaDispatchSlots.Ticket c = slots.reserve("mod",false,false);
        LuaDispatchSlots.Ticket d = slots.reserve("mask",false,false);
        slots.submit(a, () -> events.add("a")).run();
        assertNull(slots.submit(b, () -> events.add("b")));
        assertNull(slots.submit(c, () -> events.add("c")));
        slots.submit(d, () -> events.add("d")).run();
        assertEquals(Arrays.asList("a", "d"), events);
        assertNull(slots.finish(d));
        slots.finish(a).run();
        assertEquals(Arrays.asList("a", "d", "b"), events);
        slots.finish(b).run();
        assertNull(slots.finish(c));
        assertEquals(Arrays.asList("a", "d", "b", "c"), events);
        assertEquals(0, slots.size());
    }

    @Test public void ordinaryBurstRetainsAllEventsAndLimitsActiveWork() {
        LuaDispatchSlots slots=new LuaDispatchSlots(2);
        ArrayList<LuaDispatchSlots.Ticket> tickets=new ArrayList<>();
        ArrayList<Integer> delivered=new ArrayList<>();
        for(int i=0;i<5000;i++){
            int index=i;
            LuaDispatchSlots.Ticket ticket=slots.reserve("script"+i%3,false,false);
            tickets.add(ticket);
            Runnable ready=slots.submit(ticket,()->delivered.add(index));
            if(ready!=null)ready.run();
        }
        assertEquals(5000,slots.ordinarySize());
        assertEquals(5000,slots.ordinaryPeak());
        assertEquals(2,delivered.size());
        for(int i=0;i<5000;i++){
            assertEquals(i,delivered.get(i).intValue());
            Runnable ready=slots.finish(tickets.get(i));
            if(ready!=null)ready.run();
            assertTrue(delivered.size()<=Math.min(5000,i+3));
        }
        assertEquals(5000,delivered.size());
        assertEquals(0,slots.size());
    }

    @Test public void autoModBurstsRetainRawFifoWorkBeyondOrdinaryQuota() {
        LuaDispatchSlots slots = new LuaDispatchSlots(32);
        ArrayList<LuaDispatchSlots.Ticket> tickets = new ArrayList<>();
        ArrayList<Integer> prepared = new ArrayList<>();
        for (int i=0;i<32;i++)
            assertNotNull(slots.reserve("other"+i,false,false));
        for (int i=0;i<5000;i++) {
            final int index=i;
            LuaDispatchSlots.Ticket ticket=slots.reserve("automod",true,false);
            assertNotNull(ticket);tickets.add(ticket);
            Runnable ready=slots.submit(ticket,()->prepared.add(index));
            if (ready!=null) ready.run();
        }
        assertEquals(Arrays.asList(0),prepared);
        assertEquals(5000,slots.autoModSize());
        assertEquals(32,slots.ordinarySize());
        assertEquals(5000,slots.autoModPeak());
        for (int i=0;i<tickets.size();i++) {
            assertEquals(i+1,prepared.size());
            assertEquals(i,prepared.get(i).intValue());
            Runnable next=slots.finish(tickets.get(i));
            if (next!=null) next.run();
        }
        assertEquals(0,slots.autoModSize());
        assertEquals(32,slots.ordinarySize());
        assertEquals(5032-5000,slots.clearAndCount());
        assertEquals(0,slots.size());
    }

    @Test public void harvesterHasIndependentFifoBeyondBothOtherQueues() {
        LuaDispatchSlots slots=new LuaDispatchSlots(32);
        for(int i=0;i<32;i++)assertNotNull(slots.reserve("ordinary"+i,false,false));
        LuaDispatchSlots.Ticket mod=slots.reserve("mod",true,false);
        slots.submit(mod,()->{}).run();
        ArrayList<LuaDispatchSlots.Ticket> tickets=new ArrayList<>();
        ArrayList<Integer> delivered=new ArrayList<>();
        for(int i=0;i<5000;i++) {
            final int index=i;
            LuaDispatchSlots.Ticket ticket=slots.reserve("harvester",false,true);
            assertNotNull(ticket);tickets.add(ticket);
            Runnable ready=slots.submit(ticket,()->delivered.add(index));
            if(ready!=null)ready.run();
        }
        LuaDispatchSlots.Ticket command=slots.reserve("harvester",false,true);
        assertNull(slots.submit(command,()->delivered.add(5000)));
        assertEquals(5001,slots.harvesterSize());
        assertEquals(1,slots.autoModSize());assertEquals(32,slots.ordinarySize());
        assertEquals(Arrays.asList(0),delivered);
        for(int i=0;i<tickets.size();i++) {
            assertEquals(i+1,delivered.size());assertEquals(i,delivered.get(i).intValue());
            slots.finish(tickets.get(i)).run();
        }
        assertEquals(5001,delivered.size());assertEquals(5000,delivered.get(5000).intValue());
        assertNull(slots.finish(command));assertEquals(0,slots.harvesterSize());
        assertEquals(5001,slots.harvesterPeak());assertEquals(1,slots.autoModSize());
        assertEquals(33,slots.clearAndCount());
        assertEquals(0,slots.size());
    }

    @Test public void harvesterCancellationDoesNotLeakQuotaOrExecuteOldWork() {
        LuaDispatchSlots slots=new LuaDispatchSlots(1);
        LuaDispatchSlots.Ticket first=slots.reserve("harvester",false,true);
        LuaDispatchSlots.Ticket second=slots.reserve("harvester",false,true);
        slots.submit(first,()->{}).run();
        assertNull(slots.submit(second,()->fail("Cancelled collector work ran")));
        slots.clear();
        assertEquals(0,slots.harvesterSize());assertNull(slots.finish(first));
        assertNull(slots.finish(second));
        assertNotNull(slots.reserve("ordinary",false,false));
        assertNotNull(slots.reserve("harvester",false,true));
        assertEquals(1,slots.ordinarySize());assertEquals(1,slots.harvesterSize());
    }

    @Test public void fiveThousandDiskRowsUseOneSlotAndDoNotOvertakeACommand() {
        LuaDispatchSlots slots=new LuaDispatchSlots(32);
        LuaInboxBatch batch=new LuaInboxBatch("mod",1,0,5000,0);
        LuaDispatchSlots.Ticket current=slots.reserve("mod",true,false);
        current.inboxBatch=batch;
        slots.submit(current,()->{}).run();
        LuaDispatchSlots.Ticket command=slots.reserve("mod",true,false);
        ArrayList<String> order=new ArrayList<>();
        assertNull(slots.submit(command,()->order.add("command")));
        LuaDispatchSlots.Ticket later=slots.reserve("mod",true,false);
        assertNull(slots.submit(later,()->order.add("later")));
        for(int i=1;i<=5000;i++) {
            assertTrue(i>batch.after&&i<=batch.through);
            batch.after=i;
            assertEquals(3,slots.size());
            if(i<5000) {
                LuaDispatchSlots.Ticket old=current;
                current=slots.continueInbox(old);
                assertNotNull(current);
                assertFalse(slots.valid(old));
                assertNull(slots.finish(old));
                assertTrue(order.isEmpty());
            }
        }
        assertEquals(batch.through,batch.after);
        slots.finish(current).run();
        slots.finish(command).run();
        assertEquals(Arrays.asList("command","later"),order);
        slots.finish(later);
        assertEquals(0,slots.size());assertEquals(3,slots.autoModPeak());
    }

    @Test public void inboxMembershipIsSharedAndNeverInferredFromAnId() {
        LuaInboxMembership memberships=new LuaInboxMembership();
        Object old=new Object(),replacement=new Object();
        long first=memberships.id(old);
        for(int i=0;i<5000;i++)assertEquals(first,memberships.id(old));
        assertEquals(1,memberships.size());
        long next=memberships.id(replacement);
        assertNotEquals(first,next);
        assertSame(old,memberships.token(first));assertSame(replacement,memberships.token(next));
        assertEquals(0,memberships.id(null));
        assertNull(memberships.token(0));assertNull(memberships.token(next+1));
        assertEquals(2,memberships.size());
    }

    @Test public void autoModCancellationDoesNotPrepareDeferredEventsOrLeakQuota() {
        LuaDispatchSlots slots=new LuaDispatchSlots(1);
        LuaDispatchSlots.Ticket a=slots.reserve("automod",true,false);
        LuaDispatchSlots.Ticket b=slots.reserve("automod",true,false);
        slots.submit(a,()->{});
        assertNull(slots.submit(b,()->fail("Cancelled event prepared")));
        assertEquals(2,slots.clearAndCount());
        assertEquals(0,slots.autoModSize());
        assertNull(slots.finish(a));
        assertNull(slots.finish(b));
        assertNotNull(slots.reserve("ordinary",false,false));
        assertNotNull(slots.reserve("automod",true,false));
    }

    @Test public void oldRepliesAndCancelledDeferredEventsCannotReleaseNewGeneration() {
        LuaDispatchSlots slots = new LuaDispatchSlots(2);
        LuaDispatchSlots.Ticket a = slots.reserve("mod",false,false);
        LuaDispatchSlots.Ticket b = slots.reserve("mod",false,false);
        slots.submit(a, () -> {});
        assertNull(slots.submit(b, () -> fail("Cancelled event ran")));
        assertNull(slots.finish(b));
        slots.clear();
        LuaDispatchSlots.Ticket c = slots.reserve("mod",false,false);
        assertNotNull(slots.submit(c, () -> {}));
        assertNull(slots.finish(a));
        assertTrue(slots.valid(c));
        assertEquals(1, slots.size());
        assertNull(slots.finish(c));
        assertEquals(0, slots.size());
    }
}
