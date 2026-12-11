package io.mrarm.irc.identity;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityRecognitionArchiveTest {
    private Context context;
    private IdentityArchive archive;
    private long now;
    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        archive=new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);
        IdentityArchiveSettings.setRetentionDays(context,30);
        now=System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION).commit();
    }
    private IdentityRecognition.Sample s(String network,String nick,String ident,String host,String account,long at) {
        return new IdentityRecognition.Sample(network,IRCCaseMapping.RFC1459,nick,ident,host,account,at);
    }
    private void write(IdentityRecognition.Sample... samples) {
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        for(IdentityRecognition.Sample sample:samples)events.add(new IdentityRecognition.Event(sample));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
    }
    @Test public void candidatesPreserveDistinctAccountsAndNetworkBoundaries() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","account1",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","account2",now);
        IdentityRecognition.Sample c=s("two","Alice","abcdef","host1","account1",now);
        write(a,b,c,a);
        long id=archive.findObservationNode(a), other=archive.findObservationNode(b);
        assertTrue(id>0);assertNotEquals(id,other);
        IdentityArchive.Candidates candidates=archive.findCandidates(a,32);
        assertEquals(2,candidates.ids.size());assertTrue(candidates.ambiguous());
        assertTrue(candidates.ids.contains(other));
        assertFalse(candidates.ids.contains(archive.findObservationNode(c)));
        archive.close();
        assertEquals(id,archive.findObservationNode(a));
        assertEquals(2,archive.related(id,now,32).ids.size());
    }
    @Test public void graphCanSplitWithoutDeletingRawHistory() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","",now);
        IdentityRecognition.Sample c=s("one","Carol","abcdef","host2","",now);
        write(a,b,c);
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b),ci=archive.findObservationNode(c);
        assertEquals(2,archive.findCandidates(a,32).ids.size());
        assertEquals(3,archive.related(ai,now,32).ids.size());
        IdentityArchive.Evidence edge=archive.related(ai,now,32).evidence.stream()
                .filter(e->e.from==bi&&e.to==ci).findFirst().get();
        archive.suppressKey(bi,edge.kind,edge.key,true);
        assertEquals(2,archive.related(ai,now,32).ids.size());
        write(b);
        assertEquals(2,archive.related(ai,now,32).ids.size());
        assertNotNull(archive.readIdentity(ci));
        archive.suppressKey(bi,edge.kind,edge.key,false);
        assertEquals(3,archive.related(ai,now,32).ids.size());
        assertFalse(archive.related(ai,now,1).complete);
    }
    @Test public void explicitNickChangeConnectsEvenWithoutEligibleKeysAndIsReversible() {
        IdentityRecognition.Sample a=s("one","Guest1","guest","localhost",null,now);
        IdentityRecognition.Sample b=s("one","Guest2","guest","localhost",null,now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(a,b,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b);
        assertTrue(ai>0&&bi>0);
        assertTrue(archive.findCandidates(a,32).ids.isEmpty());
        assertEquals(2,archive.related(ai,now,32).ids.size());
        archive.suppressTransition(ai,bi,"NICK_CHANGE",true);
        assertEquals(1,archive.related(ai,now,32).ids.size());
        archive.suppressTransition(ai,bi,"NICK_CHANGE",false);
        assertEquals(2,archive.related(ai,now,32).ids.size());
        assertEquals(0,archive.findObservationNode(s("one","Guest1","guest","localhost",null,now)));
    }
    @Test public void technicalExpiryDoesNotRefreshUnobservedKeysOrExpireAccounts() {
        long old=now-20L*86400000L, future=now+11L*86400000L;
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","account1",old);
        IdentityRecognition.Sample b=s("one","Bob","abcdef","host1","account2",now);
        write(a,b);
        assertEquals(2,archive.related(archive.findObservationNode(b),now,32).ids.size());
        IdentityRecognition.Sample query=s("one","Alice","abcdef","host1","account1",future);
        IdentityArchive.Candidates candidates=archive.findCandidates(query,32);
        assertTrue(candidates.evidence.stream().anyMatch(e->e.kind.equals("ACCOUNT")));
        assertFalse(candidates.evidence.stream().anyMatch(e->e.to==archive.findObservationNode(a)
                &&!e.kind.equals("ACCOUNT")));
        archive.maintain(future,true);
        assertEquals(1,archive.related(archive.findObservationNode(b),future,32).ids.size());
        assertTrue(archive.findCandidates(query,32).evidence.stream().anyMatch(e->e.kind.equals("ACCOUNT")));
    }
    @Test public void staleQueueGenerationCannotRecreateClearedArchive() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","",now);
        long previous=IdentityArchive.generation();
        assertTrue(archive.clear());
        assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(a)),previous));
        assertEquals(0,archive.findObservationNode(a));
    }
}
