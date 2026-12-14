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
