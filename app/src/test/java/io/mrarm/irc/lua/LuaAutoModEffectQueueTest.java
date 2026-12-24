package io.mrarm.irc.lua;

import org.junit.Test;
import static org.junit.Assert.*;

public class LuaAutoModEffectQueueTest {
    @Test public void independentLanesPreserveAllEffectsWithinSameDecision() {
        LuaAutoModEffectQueue<String> q=new LuaAutoModEffectQueue<>();
        LuaAutoModEffectQueue.Entry<String> warning=q.offer("A","warning0");
        for(int i=1;i<5000;i++)assertNull(q.offer("A","warning"+i));
        LuaAutoModEffectQueue.Entry<String> next=q.offerBatch("A",true,
                java.util.Arrays.asList("associated warning","mute","remove voice"));
        assertNotNull(next);assertTrue(next.sanction);assertTrue(q.isHead(warning));
        assertEquals(5000,q.pendingCount("A",false));assertEquals(3,q.pendingCount("A",true));
        assertEquals("associated warning",next.effect);
        next=q.complete(next);assertEquals("mute",next.effect);
        next=q.complete(next);assertEquals("remove voice",next.effect);
        assertNull(q.complete(next));assertTrue(q.isHead(warning));
        assertEquals(5000,q.clearServer("A"));assertEquals(0,q.size());
    }

    @Test public void bothLanesInvalidateOldHeadsWithoutAffectingOtherNetwork() {
        LuaAutoModEffectQueue<Integer> q=new LuaAutoModEffectQueue<>();
        LuaAutoModEffectQueue.Entry<Integer> w=q.offer("A",1);
        LuaAutoModEffectQueue.Entry<Integer> s=q.offerBatch("A",true,java.util.Arrays.asList(2,3));
        LuaAutoModEffectQueue.Entry<Integer> b=q.offerBatch("B",true,java.util.Collections.singletonList(4));
        assertEquals(3,q.clearServer("A"));
        assertFalse(q.isHead(w));assertFalse(q.isHead(s));assertTrue(q.isHead(b));
        assertEquals(1,q.size());
    }

    @Test public void burstBeyondOldLimitsIsOrderedAndOnlyHeadIsScheduled() {
        LuaAutoModEffectQueue<Integer> queue=new LuaAutoModEffectQueue<>();
        LuaAutoModEffectQueue.Entry<Integer> next=queue.offer("one",0);
        assertNotNull(next);
        for(int i=1;i<5000;i++)assertNull(queue.offer("one",i));
        assertEquals(5000,queue.size());
        assertEquals(5000,queue.peak());
        for(int i=0;i<5000;i++) {
            assertNotNull(next);
            assertTrue(queue.isHead(next));
            assertEquals(i,next.effect.intValue());
            LuaAutoModEffectQueue.Entry<Integer> old=next;
            next=queue.complete(next);
            assertFalse(queue.isHead(old));
            assertNull(queue.complete(old));
        }
        assertNull(next);assertEquals(0,queue.size());
    }

    @Test public void aFullPacerDoesNotRemoveWaitingAutomaticAction() {
        LuaModerationPacer pacer=new LuaModerationPacer();
        java.util.List<LuaModerationPacer.Slot> occupied=new java.util.ArrayList<>();
        for(int i=0;i<LuaModerationPacer.MAX_PENDING_PER_SERVER;i++)
            occupied.add(pacer.reserve("a","manual"+i,0));
        LuaAutoModEffectQueue<String> queue=new LuaAutoModEffectQueue<>();
        LuaAutoModEffectQueue.Entry<String> head=queue.offer("a","warning or sanction");
        queue.offer("a","next");
        assertNull(pacer.reserve("a","auto",0));
        assertTrue(queue.isHead(head));assertEquals(2,queue.size());
        for(LuaModerationPacer.Slot slot:occupied){assertNotNull(slot);pacer.complete(slot);}
        assertNotNull(pacer.reserve("a","auto",120000));
        assertTrue(queue.isHead(head));assertEquals(2,queue.size());
        assertEquals("next",queue.complete(head).effect);
    }

    @Test public void invalidationCannotCompleteReplacementAndOtherNetworksContinue() {
        LuaAutoModEffectQueue<String> queue=new LuaAutoModEffectQueue<>();
        LuaAutoModEffectQueue.Entry<String> old=queue.offer("a","warning");
        assertNull(queue.offer("a","mute"));
        LuaAutoModEffectQueue.Entry<String> other=queue.offer("b","kick");
        assertEquals(2,queue.clearServer("a"));
        LuaAutoModEffectQueue.Entry<String> replacement=queue.offer("a","new");
        assertFalse(queue.isHead(old));
        assertNull(queue.complete(old));
        assertTrue(queue.isHead(replacement));
        assertTrue(queue.isHead(other));
        assertEquals(2,queue.size());
        assertEquals(2,queue.clear());
        assertEquals(0,queue.size());
    }
}
