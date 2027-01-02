package io.mrarm.irc.identity;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityCollectorWriterTest {
    private IdentityRecognition.Event event(int i,long at) {
        return new IdentityRecognition.Event(new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Nick"+i,"ident","host",null,at));
    }

    @Test public void unresolvedNetworkDoesNotWriteUntilAssociationBecomesAvailable() {
        Context context=ApplicationProvider.getApplicationContext();
        IdentityArchiveSettings.setEnabled(context,true);
        try {
            java.util.concurrent.atomic.AtomicReference<String> network=new java.util.concurrent.atomic.AtomicReference<>("");
            ArrayDeque<Runnable> jobs=new ArrayDeque<>();
            List<IdentityRecognition.Event> saved=new ArrayList<>();
            IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->jobs.add(job),
                    (events,g)->{saved.addAll(events);return true;});
            IdentityCollector collector=new IdentityCollector(context,network::get,writer,null);
            long now=System.currentTimeMillis();
            collector.observe(IRCCaseMapping.RFC1459,"Nick","abcdef","host",null,
                    null,null,null,null,"JOIN",now);
            assertTrue(jobs.isEmpty());assertFalse(collector.enabled());
            network.set(IdentityRecognition.network("SimosNap"));
            collector.observe(IRCCaseMapping.RFC1459,"Nick","abcdef","host",null,
                    null,null,null,null,"JOIN",now+1);
            assertEquals(1,jobs.size());assertTrue(collector.enabled());
            jobs.remove().run();
            assertEquals(1,saved.size());assertEquals(IdentityRecognition.SIMOSNAP,saved.get(0).before.network);
        } finally {IdentityArchiveSettings.setEnabled(context,false);}
    }

    @Test public void liveScopesAreNotEvictedByOtherSharedMembers() {
        Context context=ApplicationProvider.getApplicationContext();
        io.mrarm.chatlib.irc.IrcIdentityCache cache=new io.mrarm.chatlib.irc.IrcIdentityCache();
        IdentityArchiveSettings.setEnabled(context,true);
        try {
            IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->{},
                    (events,g)->true);
            IdentityCollector collector=new IdentityCollector(context,"one",writer,cache);
            long now=System.currentTimeMillis();
            for(int i=0;i<4500;i++) {
                String nick="Nick"+i;
                cache.memberJoined("#room",nick);
                cache.note(nick,"ident","host",null);
                collector.observe(IRCCaseMapping.RFC1459,nick,"ident","host",null,
                        null,null,null,null,"JOIN",now);
            }
            String first=collector.liveScope(IRCCaseMapping.RFC1459,"Nick0","ident","host",null);
            assertNotNull(first);
            collector.pruneScopes();
            assertEquals(first,collector.liveScope(IRCCaseMapping.RFC1459,"Nick0","ident","host",null));
            cache.memberLeft("#room","Nick0");
            collector.pruneScopes();
            assertNull(collector.liveScope(IRCCaseMapping.RFC1459,"Nick0","ident","host",null));
        } finally {IdentityArchiveSettings.setEnabled(context,false);}
    }

    @Test public void incompleteTransitionPreservesValidSourceAndIsolatesSession() {
        Context context=ApplicationProvider.getApplicationContext();
        IdentityArchiveSettings.setEnabled(context,true);
        try {
            ArrayDeque<Runnable> jobs=new ArrayDeque<>();
            List<IdentityRecognition.Event> saved=new ArrayList<>();
            IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->jobs.add(job),
                    (events,g)->{saved.addAll(events);return true;});
            IdentityCollector collector=new IdentityCollector(context,"one",writer,null);
            long now=System.currentTimeMillis();
            IRCCaseMapping m=IRCCaseMapping.RFC1459;
            collector.observe(m,"Alice","ident","host",null,"Bob",null,null,"verified",
                    "CHGHOST",now);
            assertNull(collector.liveScope(m,"Alice","ident","host",null));
            jobs.remove().run();
            assertEquals(2,saved.size());
            assertEquals("Alice",saved.get(0).before.nick);
            assertTrue(saved.get(0).before.valid());
            assertNull(saved.get(0).after);
            assertEquals("verified",saved.get(1).before.account);
            assertTrue(saved.get(1).before.accountObservation());
            assertFalse(saved.get(1).before.valid());
            assertNull(saved.get(1).after);
            collector.observe(m,"Bob","ident","host","verified",null,null,null,null,null,now+1);
            jobs.remove().run();
            assertNotEquals(saved.get(0).before.sessionScope,saved.get(2).before.sessionScope);
        } finally {IdentityArchiveSettings.setEnabled(context,false);}
    }

    @Test public void explicitNickAndAccountChangesKeepTheTransportSessionToken() {
        Context context=ApplicationProvider.getApplicationContext();
        IdentityArchiveSettings.setEnabled(context,true);
        try {
            ArrayDeque<Runnable> jobs=new ArrayDeque<>();
            List<IdentityRecognition.Event> saved=new ArrayList<>();
            IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->jobs.add(job),
                    (events,g)->{saved.addAll(events);return true;});
            IdentityCollector collector=new IdentityCollector(context,"one",writer,null);
            long now=System.currentTimeMillis();
            IRCCaseMapping m=IRCCaseMapping.RFC1459;
            collector.observe(m,"OldNick","oldIdent","old.host",null,null,null,null,null,null,now);
            jobs.remove().run();
            String session=saved.get(0).before.sessionScope;
            assertFalse(session.isEmpty());

            collector.observe(m,"OldNick","oldIdent","old.host",null,"NewNick","newIdent","new.host",
                    "firstAccount","NICK_CHANGE",now+1);
            jobs.remove().run();
            IdentityRecognition.Event nick=saved.get(1);
            assertEquals(IdentityRecognition.Kind.NICK_CHANGE,nick.transition);
            assertEquals(session,nick.before.sessionScope);
            assertEquals(session,nick.after.sessionScope);
            assertEquals(session,collector.liveScope(m,"NewNick","newIdent","new.host","firstAccount"));

            collector.observe(m,"NewNick","newIdent","new.host",null,"NewNick","newIdent","new.host",
                    "secondAccount","ACCOUNT_CHANGE",now+2);
            jobs.remove().run();
            IdentityRecognition.Event account=saved.get(2);
            assertEquals(IdentityRecognition.Kind.ACCOUNT_CHANGE,account.transition);
            assertEquals(session,account.before.sessionScope);
            assertEquals(session,account.after.sessionScope);
            assertEquals(session,collector.liveScope(m,"NewNick","newIdent","new.host","secondAccount"));
        } finally {IdentityArchiveSettings.setEnabled(context,false);}
    }

    @Test public void scopedSamplePreservesNormalizedFieldsAndKeys() {
        IdentityRecognition.Sample raw=new IdentityRecognition.Sample("one",null,"Alice","abcdef","host","0",1234);
        IdentityRecognition.Sample scoped=raw.withScope("session");
        assertEquals(raw.tuple(),scoped.tuple());
        assertEquals(raw.at,scoped.at);
        assertEquals("session",scoped.sessionScope);
        assertEquals("",raw.sessionScope);
        assertEquals(raw.mapping,scoped.mapping);
        assertEquals(raw.account,scoped.account);
        assertEquals(raw.valid(),scoped.valid());
        assertEquals(IdentityRecognition.keys(raw).size(),IdentityRecognition.keys(scoped).size());
    }

    @Test public void ordinaryTrafficCoalescesWithinTwoSeconds() {
        Context context=ApplicationProvider.getApplicationContext();
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<Long> delays=new ArrayList<>();
        List<IdentityRecognition.Event> saved=new ArrayList<>();
        IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->{
            jobs.add(job);delays.add(delay);
        },(events,g)->{saved.addAll(events);return true;});
        long g=IdentityArchive.generation(),now=System.currentTimeMillis();
        for(int i=0;i<5;i++)writer.offer(event(i,now+i*150),g);
        assertEquals(java.util.Collections.singletonList(2000L),delays);
        jobs.remove().run();
        assertEquals(5,saved.size());
        for(int i=0;i<5;i++)assertEquals("Nick"+i,saved.get(i).before.nick);
    }

    @Test public void arrivalsDuringCommitJoinNextWindow(){
        Context context=ApplicationProvider.getApplicationContext();
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<Long> delays=new ArrayList<>();
        List<Integer> sizes=new ArrayList<>();
        long g=IdentityArchive.generation(),now=System.currentTimeMillis();
        IdentityCollector.Writer[] holder=new IdentityCollector.Writer[1];
        holder[0]=new IdentityCollector.Writer(context,(job,delay)->{jobs.add(job);delays.add(delay);},
                (events,epoch)->{
                    sizes.add(events.size());
                    if(sizes.size()==1)holder[0].offer(event(1,now+1),g);
                    return true;
                });
        holder[0].offer(event(0,now),g);
        jobs.remove().run();
        assertEquals(java.util.Collections.singletonList(1),sizes);
        holder[0].offer(event(2,now+2),g);
        jobs.remove().run();
        assertEquals(java.util.Arrays.asList(1,2),sizes);
        assertEquals(java.util.Arrays.asList(2000L,2000L),delays);
        assertTrue(jobs.isEmpty());
    }

    @Test public void burstBeyondOldQueueLimitPreservesEveryDistinctObservation() {
        Context context=ApplicationProvider.getApplicationContext();
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<IdentityRecognition.Event> saved=new ArrayList<>();
        IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->jobs.add(job),
                (events,g)->{assertTrue(events.size()<=128);saved.addAll(events);return true;});
        long g=IdentityArchive.generation(),now=System.currentTimeMillis();
        for(int i=0;i<5000;i++)writer.offer(event(i,now),g);
        assertEquals(1,jobs.size());
        jobs.remove().run();
        assertEquals(5000,saved.size());
        for(int i=0;i<5000;i++)assertEquals("Nick"+i,saved.get(i).before.nick);
        assertTrue(jobs.isEmpty());
    }

    @Test public void transientFailureRetriesInOrderAndGenerationChangeInvalidatesOldWork() {
        Context context=ApplicationProvider.getApplicationContext();
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<IdentityRecognition.Event> saved=new ArrayList<>();
        int[] attempts={0};
        IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->jobs.add(job),
                (events,g)->{
                    if(attempts[0]++==0)throw new IllegalStateException("transient");
                    saved.addAll(events);return true;
                });
        long g=IdentityArchive.generation(),now=System.currentTimeMillis();
        writer.offer(event(0,now),g);
        jobs.remove().run();
        writer.offer(event(1,now),g);
        jobs.remove().run();
        assertEquals(2,saved.size());
        assertEquals("Nick0",saved.get(0).before.nick);
        assertEquals("Nick1",saved.get(1).before.nick);
        writer.offer(event(2,now),g);
        IdentityArchive.invalidatePending();
        writer.offer(event(3,now),IdentityArchive.generation());
        jobs.remove().run();
        assertEquals(3,saved.size());
        assertEquals("Nick3",saved.get(2).before.nick);
    }

    @Test public void failedOldGenerationCannotRequeueAheadOfNewGeneration() {
        Context context=ApplicationProvider.getApplicationContext();
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        List<IdentityRecognition.Event> saved=new ArrayList<>();
        long g=IdentityArchive.generation(),now=System.currentTimeMillis();
        IdentityCollector.Writer[] holder=new IdentityCollector.Writer[1];
        holder[0]=new IdentityCollector.Writer(context,(job,delay)->jobs.add(job),(events,epoch)->{
            if(epoch==g) {
                IdentityArchive.invalidatePending();
                holder[0].offer(event(1,now),IdentityArchive.generation());
                throw new IllegalStateException("obsolete transaction");
            }
            saved.addAll(events);
            return true;
        });
        holder[0].offer(event(0,now),g);
        jobs.remove().run();
        assertEquals(1,saved.size());
        assertEquals("Nick1",saved.get(0).before.nick);
        assertTrue(jobs.isEmpty());
    }
}
