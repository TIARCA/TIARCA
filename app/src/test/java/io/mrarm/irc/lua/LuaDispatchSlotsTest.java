package io.mrarm.irc.lua;

import io.mrarm.chatlib.irc.IrcIdentityCache;
import org.junit.Test;
import static org.junit.Assert.*;

public class LuaDispatchSlotsTest {
    @Test public void oneActiveTicketPerScriptIndependentAcrossNetworks(){
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaDispatchSlots.Ticket a=slots.reserve("mod",1,"a");
        assertNotNull(a);assertNull(slots.reserve("mod",2,"b"));
        LuaDispatchSlots.Ticket b=slots.reserve("harvester",3,"c");
        LuaDispatchSlots.Ticket c=slots.reserve("ordinary",4,"d");
        assertTrue(slots.busy("mod"));assertEquals(3,slots.size());
        slots.finish(a);assertFalse(slots.valid(a));
        LuaDispatchSlots.Ticket replacement=slots.reserve("mod",2,"b");
        assertNotNull(replacement);slots.finish(a);assertTrue(slots.valid(replacement));
        slots.finish(b);slots.finish(c);slots.finish(replacement);
        assertEquals(0,slots.size());assertEquals(3,slots.peak());
    }

    @Test public void fiveThousandAdmissionsReuseActiveTicketsWithoutWaitingClosures(){
        LuaDispatchSlots slots=new LuaDispatchSlots();
        for(int i=0;i<5000;i++){
            String script="script"+i%3;
            LuaDispatchSlots.Ticket ticket=slots.reserve(script,i+1,"s:"+i);
            assertNotNull(ticket);assertEquals(i+1,ticket.inboxId);
            assertNull(slots.reserve(script,i+2,"next"));slots.finish(ticket);
        }
        assertEquals(0,slots.size());assertEquals(1,slots.peak());
    }

    @Test public void cancellationAndObsoleteRepliesCannotReleaseReplacement(){
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaDispatchSlots.Ticket first=slots.reserve("mod",1,"a"),second=slots.reserve("harvester",2,"b");
        assertEquals(2,slots.clearAndCount());assertFalse(slots.valid(first));assertFalse(slots.valid(second));
        LuaDispatchSlots.Ticket replacement=slots.reserve("mod",1,"a");
        slots.finish(first);slots.finish(second);
        assertTrue(slots.valid(replacement));assertEquals(1,slots.size());
        slots.finish(replacement);assertEquals(0,slots.size());
    }

    @Test public void boundedRunAdvancesOnlyCommittedCurrentTickets(){
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaDispatchSlots.Ticket first=slots.reserve("mod",1,"net-a:1");
        assertNotNull(first);
        assertNull(slots.advance(first,2,"net-b:2"));
        first.committed=true;
        assertNull(slots.advance(first,2,"net-b:2")); // Receipt is not retired yet.
        first.removed=true;first.preserveInbox=true;
        assertNull(slots.advance(first,2,"net-b:2"));
        first.preserveInbox=false;
        LuaDispatchSlots.Ticket current=slots.advance(first,2,"net-b:2");
        assertNotNull(current);assertFalse(slots.valid(first));assertTrue(slots.valid(current));
        assertNull(slots.advance(first,3,"obsolete"));
        slots.finish(first);assertTrue(slots.valid(current));
        for(int i=3;i<=8;i++){
            current.committed=true;current.removed=true;
            current=slots.advance(current,i,"source:"+i);
            assertNotNull(current);
        }
        current.committed=true;current.removed=true;
        assertNull(slots.advance(current,9,"source:9"));
        slots.finish(current);
        assertFalse(slots.busy("mod"));
    }

    @Test public void logicalAdvanceRequiresAcknowledgedCurrentDecision(){
        LuaDispatchSlots slots=new LuaDispatchSlots();
        LuaDispatchSlots.Ticket first=slots.reserve("mod",1,"session:1");
        first.committed=true;
        assertNull(slots.advanceLogical(first,2,"session:2",false));
        assertNull(slots.advanceLogical(first,1,"session:1",true));
        LuaDispatchSlots.Ticket next=slots.advanceLogical(first,2,"session:2",true);
        assertNotNull(next);
        assertFalse(slots.valid(first));assertTrue(slots.valid(next));
        assertFalse(first.removed);
        assertNull(slots.advanceLogical(first,3,"session:3",true));
        next.committed=true;next.preserveInbox=true;
        assertNull(slots.advanceLogical(next,3,"session:3",true));
    }

    @Test public void membershipIdsBelongToAuthoritativeLiveSession(){
        IrcIdentityCache cache=new IrcIdentityCache();
        cache.memberJoined("#room","Alice");
        Object old=cache.membershipToken("#room","Alice");
        long id=IrcIdentityCache.membershipId(old);assertTrue(id>0);
        for(int i=0;i<5000;i++)assertEquals(id,IrcIdentityCache.membershipId(cache.membershipToken("#room","Alice")));
        cache.memberLeft("#room","Alice");assertNull(cache.membershipToken("#room","Alice"));
        cache.memberJoined("#room","Alice");
        assertNotEquals(id,IrcIdentityCache.membershipId(cache.membershipToken("#room","Alice")));
        assertEquals(0,IrcIdentityCache.membershipId(null));assertEquals(0,IrcIdentityCache.membershipId(new Object()));
    }
}
