package io.mrarm.irc.lua;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.identity.IdentityRecognition;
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
public class LuaArchiveIdentityTest {
    private Context context;
    private IdentityArchive archive;
    private long now;
    private static final String NET = IdentityRecognition.SIMOSNAP;
    private static final IRCCaseMapping MAPPING = IRCCaseMapping.RFC1459;

    private static String resolveObserved(LuaArchiveIdentity bridge,Context context,String[] capture,String nick,long time){
        return bridge.resolveQueued(context,bridge.anchor(context,capture,nick,System.currentTimeMillis(),time));
    }

    @Before public void setup() {
        context = ApplicationProvider.getApplicationContext();
        archive = IdentityArchive.get(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context, true);
        now = System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION).commit();
    }
    private IdentityRecognition.Sample observation(String net, String nick, String ident, String host, String account) {
        return new IdentityRecognition.Sample(net, MAPPING, nick, ident, host, account, now);
    }
    private String[] capture(String ident, String host, String account) {
        return LuaArchiveIdentity.capture(context, new String[]{ident, host, "", account, ""}, NET, MAPPING);
    }
    @Test public void componentOnlyContainsNativeNodeIds() {
        assertEquals("2,9,10",LuaArchiveIdentity.componentIds(9,Arrays.asList(10L,9L,2L)));
    }
    @Test public void incompleteOrOversizeNeverLooksAuthoritative() {
        assertNull(LuaArchiveIdentity.componentIds(9,Collections.singletonList(2L)));
        assertNull(LuaArchiveIdentity.componentIds(9,Collections.nCopies(65,9L)));
    }
    @Test public void oversizedComponentStillExportsOnlyVerifiedSender() {
        java.util.List<IdentityRecognition.Event> events = new java.util.ArrayList<>();
        for (int i=0;i<65;i++) events.add(new IdentityRecognition.Event(
                observation(NET,"Nick"+i,"guest","host"+i,"sharedAccount")));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long node=archive.findObservationNode(observation(NET,"Nick0","guest","host0","sharedAccount"));
        assertTrue(node>0);
        assertFalse(archive.related(node,now,64).complete);
        String[] fields=resolveObserved(new LuaArchiveIdentity(),context,capture("guest","host0","sharedAccount"),"Nick0",now/1000).split("\\|",-1);
        assertEquals(Long.toString(node),fields[4]);
        assertEquals("4",fields[5]);
        assertEquals(fields[4],fields[6]);
    }
    @Test public void fullHostHistoryExpansionIsUnboundedAndHonorsSuppression() {
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        for(int i=0;i<270;i++)events.add(new IdentityRecognition.Event(
                observation(NET,"Many"+i,"guest","host"+i,"largeAccount")));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] captured=capture("guest","host0","largeAccount");
        String wire=resolveObserved(bridge,context,captured,"Many0",now/1000);
        assertEquals("4",wire.split("\\|",-1)[5]);
        java.util.List<Long> ids=LuaArchiveIdentity.fullInfractionNodes(context,wire);
        assertEquals(270,ids.size());
        long first=archive.findObservationNode(observation(NET,"Many0","guest","host0","largeAccount"));
        IdentityArchive.Candidates evidence=archive.relatedComplete(first,now);
        assertTrue(evidence.complete);
        assertFalse(evidence.evidence.isEmpty());
        assertEquals(new java.util.HashSet<>(evidence.ids),new java.util.HashSet<>(ids));
        long last=archive.findObservationNode(observation(NET,"Many269","guest","host269","largeAccount"));
        assertTrue(ids.contains(last));
        IdentityArchive.Evidence edge=archive.related(first,now,64).evidence.get(0);
        archive.suppressKey(first,edge.kind,edge.key,true);
        assertTrue(LuaArchiveIdentity.fullInfractionNodes(context,wire).isEmpty());
        String separated=resolveObserved(bridge,context,captured,"Many0",now/1000);
        assertEquals(Long.toString(first),separated.split("\\|",-1)[6]);
    }
    @Test public void componentCacheReusesMembershipAndInvalidatesOnGrowthAndSplit() {
        IdentityRecognition.Sample a=observation(NET,"CacheA","abcdef","same.example","");
        IdentityRecognition.Sample b=observation(NET,"CacheB","abcdef","same.example","");
        long g=IdentityArchive.generation();
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),
                new IdentityRecognition.Event(b)),g));
        long first=archive.findObservationNode(a),second=archive.findObservationNode(b);
        java.util.List<Long> ids=archive.moderationComponentIds(first,now);
        assertEquals(2,ids.size());
        assertSame(ids,archive.moderationComponentIds(second,now+1));
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                new IdentityRecognition.Sample(NET,MAPPING,"CacheA","abcdef","same.example","",now+1000))),g));
        assertSame(ids,archive.moderationComponentIds(first,now+1000));
        IdentityRecognition.Sample c=observation(NET,"CacheC","abcdef","same.example","");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(c)),g));
        assertEquals(3,archive.moderationComponentIds(first,now+1001).size());
        IdentityArchive.Evidence edge=archive.related(first,now,64).evidence.get(0);
        archive.suppressKey(first,edge.kind,edge.key,true);
        assertEquals(Collections.singletonList(first),archive.moderationComponentIds(first,now+1002));
        archive.suppressKey(first,edge.kind,edge.key,false);
        assertEquals(3,archive.moderationComponentIds(first,now+1003).size());
        assertEquals(new java.util.HashSet<>(archive.relatedComplete(first,now+1003).ids),
                new java.util.HashSet<>(archive.moderationComponentIds(first,now+1003)));
        archive.clear();
        assertTrue(archive.moderationComponentIds(first,now+1004).isEmpty());
    }

    @Test public void componentCacheExpiresAndRevivedEvidenceIsVisible() {
        IdentityArchiveSettings.setRetentionDays(context,7);
        long day=86400000L,old=now-6*day,g=IdentityArchive.generation();
        IdentityRecognition.Sample a=new IdentityRecognition.Sample(NET,MAPPING,"CacheA","abcdef","same.example","",old);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample(NET,MAPPING,"CacheB","abcdef","same.example","",old);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),new IdentityRecognition.Event(b)),g));
        long first=archive.findObservationNode(a);
        assertEquals(2,archive.moderationComponentIds(first,now).size());
        assertEquals(Collections.singletonList(first),archive.moderationComponentIds(first,now+2*day));
        // A future query must not retain an incomplete component after a delayed refresh.
        IdentityRecognition.Sample freshA=new IdentityRecognition.Sample(NET,MAPPING,"CacheA","abcdef","same.example","",now);
        IdentityRecognition.Sample freshB=new IdentityRecognition.Sample(NET,MAPPING,"CacheB","abcdef","same.example","",now);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(freshA),new IdentityRecognition.Event(freshB)),g));
        assertEquals(2,archive.moderationComponentIds(first,now+2*day).size());
    }

    @Test public void actualGraphUsesScopedEvidenceNotHostAlone() {
        IdentityRecognition.Sample a = observation(NET, "Alice", "abcde", "same.example", "acct");
        IdentityRecognition.Sample b = observation(NET, "Alice2", "abcde", "same.example", "");
        IdentityRecognition.Sample unrelated = observation(NET, "Bob", "different", "same.example", "");
        IdentityRecognition.Sample foreign = observation("endpoint:other", "Alice", "abcde", "same.example", "acct");
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),
                new IdentityRecognition.Event(b), new IdentityRecognition.Event(unrelated),
                new IdentityRecognition.Event(foreign)), IdentityArchive.generation()));
        long aId = archive.findObservationNode(a), bId = archive.findObservationNode(b);
        String[] captured = capture("abcde", "same.example", "acct");
        String actual = resolveObserved(new LuaArchiveIdentity(),context,captured,"Alice",now / 1000);
        assertEquals(Long.toString(aId),actual.split("\\|",-1)[4]);
        assertEquals(new java.util.HashSet<>(Arrays.asList(Long.toString(aId),Long.toString(bId))),
                new java.util.HashSet<>(Arrays.asList(actual.split("\\|",-1)[6].split(","))));
        assertTrue(LuaArchiveIdentity.currentNative(context, actual));
        IdentityArchive.Evidence edge = archive.related(aId, now, 64).evidence.get(0);
        archive.suppressKey(aId, edge.kind, edge.key, true);
        assertEquals(Long.toString(aId),resolveObserved(new LuaArchiveIdentity(),context,captured,"Alice",now / 1000)
                .split("\\|",-1)[6]);
    }
    @Test public void nativeNamespaceSurvivesReopenButNotClearAndHonorsSuppression() {
        LuaArchiveIdentity bridge = new LuaArchiveIdentity();
        String[] captured = capture("abcde", "same.example", "acct");
        assertFalse(IdentityArchive.exists(context));
        String first = resolveObserved(bridge,context,captured,"Alice",now / 1000);
        String[] initial = first.split("\\|", -1);
        assertEquals(7, initial.length);
        assertEquals("native", initial[0]);
        assertEquals(36, initial[3].length());
        assertEquals("0", initial[5]);
        assertEquals(initial[4], initial[6]);
        assertTrue(LuaArchiveIdentity.currentNative(context, first));
        long node = Long.parseLong(initial[4]);
        IdentityRecognition.Sample b = observation(NET, "Bob", "abcde", "same.example", "");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(b)),
                IdentityArchive.generation()));
        long other = archive.findObservationNode(b);
        String joined = resolveObserved(bridge,context,captured,"Alice",now / 1000);
        assertTrue(Arrays.asList(joined.split("\\|")[6].split(",")).contains(Long.toString(other)));
        IdentityArchive.Evidence edge = archive.related(node, System.currentTimeMillis(), 64).evidence.get(0);
        archive.suppressKey(node, edge.kind, edge.key, true);
        assertFalse(LuaArchiveIdentity.currentNative(context, joined));
        String split = resolveObserved(bridge,context,captured,"Alice",now / 1000);
        assertEquals(initial[4], split.split("\\|")[6]);
        assertEquals("0", split.split("\\|")[5]);
        archive.close();
        assertEquals(initial[3], archive.archiveInstance());
        assertTrue(archive.clear());
        assertFalse(LuaArchiveIdentity.currentNative(context, split));
        assertEquals("0", resolveObserved(bridge,context,captured,"Alice",now / 1000).split("\\|",-1)[4]);
        String recreated = resolveObserved(bridge,context,capture("abcde", "same.example", "acct"),"Alice",now / 1000);
        assertNotEquals(initial[3], recreated.split("\\|")[3]);
    }

    @Test public void nativeBridgeUsesOneAnchorAcrossDifferentConnectionScopes() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] unknown=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","",""},NET,MAPPING,"transport:1");
        String[] known=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","acct",""},NET,MAPPING,"transport:2");
        String first=resolveObserved(bridge,context,unknown,"Alice",now/1000);
        String second=resolveObserved(bridge,context,known,"Alice",now/1000);
        assertNotEquals("0",first.split("\\|",-1)[4]);
        assertEquals(first.split("\\|",-1)[4],second.split("\\|",-1)[4]);
        assertEquals("0",second.split("\\|",-1)[5]);
    }

    @Test public void nativeBridgeUsesOneAnchorForLiveSegmentAliases() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] first=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","",""},NET,MAPPING,"transport:1");
        String[] second=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","acct",""},NET,MAPPING,"transport:1");
        String a=resolveObserved(bridge,context,first,"Alice",now/1000);
        String b=resolveObserved(bridge,context,second,"Bob",now/1000);
        assertNotEquals("0",a.split("\\|",-1)[4]);
        assertEquals(a.split("\\|",-1)[4],b.split("\\|",-1)[4]);
        assertEquals(1,b.split("\\|",-1)[6].split(",").length);
    }

    @Test public void liveModerationRefreshesExactAliasAndAccountWithoutPassiveCollection() {
        IdentityArchiveSettings.setEnabled(context,false);
        long old=now-120_000L;
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=new IdentityRecognition.Sample(NET,MAPPING,
                "Alice","abcde","same.example","acct",old);
        assertTrue(archive.recordLiveRecognition(new IdentityRecognition.Event(first),g));
        long node=archive.findObservationNode(first);
        assertEquals(old,archive.readIdentity(node).lastSeen);
        assertEquals(old,archive.findAccountAnchor(NET,MAPPING,"acct").lastSeen);
        String wire=resolveObserved(new LuaArchiveIdentity(),context,capture("abcde","same.example","acct"),"Alice",now/1000);
        assertEquals(Long.toString(node),wire.split("\\|",-1)[4]);
        assertTrue(archive.readIdentity(node).lastSeen>=now);
        assertTrue(archive.findAccountAnchor(NET,MAPPING,"acct").lastSeen>=now);
    }

    @Test public void durableAnchorSurvivesOldEventAndNeverRebindsToReusedNickname() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] captured=capture("original","one.example","oldAccount");
        long old=now-600_000L;
        String anchor=bridge.anchor(context,captured,"Alice",old,old/1000);
        String node=anchor.split("\\|",-1)[4];
        assertNotEquals("0",node);
        String other=resolveObserved(bridge,context,capture("different","two.example","newAccount"),"Alice",now/1000);
        assertNotEquals(node,other.split("\\|",-1)[4]);
        String resolved=bridge.resolveQueued(context,anchor);
        assertEquals(node,resolved.split("\\|",-1)[4]);
        assertEquals(Long.parseLong(node),archive.findObservationNode(
                new IdentityRecognition.Sample(NET,MAPPING,"Alice","original","one.example","oldAccount",old)));
        assertEquals(old,archive.readIdentity(Long.parseLong(node)).lastSeen);
        assertEquals("0",bridge.anchor(context,captured,"Alice",old,old/1000+301).split("\\|",-1)[4]);
        archive.clear();
        assertEquals("0",bridge.resolveQueued(context,anchor).split("\\|",-1)[4]);
    }

    @Test public void queuedAnchorRecomputesComponentAfterSuppression() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] captured=capture("abcde","same.example","acct");
        String anchor=bridge.anchor(context,captured,"Alice",now,now/1000);
        long first=Long.parseLong(anchor.split("\\|",-1)[4]);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                observation(NET,"Bob","abcde","same.example",""))),IdentityArchive.generation()));
        String joined=bridge.resolveQueued(context,anchor);
        assertEquals(2,joined.split("\\|",-1)[6].split(",").length);
        IdentityArchive.Evidence edge=archive.related(first,now,64).evidence.get(0);
        archive.suppressKey(first,edge.kind,edge.key,true);
        assertEquals(Long.toString(first),bridge.resolveQueued(context,anchor).split("\\|",-1)[6]);
    }

    @Test public void nativeModerationWorksWithPassiveCollectionDisabled() {
        IdentityArchiveSettings.setEnabled(context,false);
        assertFalse(IdentityArchive.exists(context));
        String[] captured=capture("abcde","same.example","");
        assertEquals(LuaArchiveIdentity.CAPTURE_FIELDS,captured.length);
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String wire=resolveObserved(bridge,context,captured,"Alice",now/1000);
        assertNotEquals("0",wire.split("\\|",-1)[4]);
        assertTrue(LuaArchiveIdentity.currentNative(context,wire));
        assertTrue(IdentityArchive.exists(context));
        archive.clear();
        assertFalse(LuaArchiveIdentity.currentNative(context,wire));
        assertEquals("0",resolveObserved(bridge,context,captured,"Alice",now/1000).split("\\|",-1)[4]);
    }

    /** Host-side diagnostic workload, not an Android performance guarantee. */
    @Test public void auditComponentCacheWorkload() {
        java.util.List<IdentityRecognition.Event> events = new java.util.ArrayList<>();
        java.util.List<IdentityRecognition.Sample> samples = new java.util.ArrayList<>();
        for (int i=0;i<32;i++) {
            IdentityRecognition.Sample sample=observation(NET,"AuditNick"+i,"guest","host"+i,"auditAccount");
            samples.add(sample);
            events.add(new IdentityRecognition.Event(sample));
        }
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long[] nodes=new long[samples.size()];
        for(int i=0;i<nodes.length;i++) {
            nodes[i]=archive.findObservationNode(samples.get(i));
            assertTrue(nodes[i]>0);
        }
        java.util.List<Long> initial=archive.moderationComponentIds(nodes[0],now);
        assertEquals(32,initial.size());
        for(long node:nodes)assertSame(initial,archive.moderationComponentIds(node,now));

        // Force cache invalidation outside the measured query; DB and graph
        // stay the same. Reference identity detects actual cache reuse.
        final int coldQueries=20,warmQueries=200;
        long coldNanos=0,warmNanos=0;
        int coldHits=0,warmHits=0;
        java.util.List<Long> current=initial;
        for(int i=0;i<coldQueries;i++) {
            IdentityArchive.invalidatePending();
            long start=System.nanoTime();
            java.util.List<Long> next=archive.moderationComponentIds(nodes[i%nodes.length],now);
            coldNanos+=System.nanoTime()-start;
            if(next==current)coldHits++;
            assertEquals(new java.util.HashSet<>(initial),new java.util.HashSet<>(next));
            current=next;
        }
        for(int i=0;i<warmQueries;i++) {
            long start=System.nanoTime();
            java.util.List<Long> next=archive.moderationComponentIds(nodes[i%nodes.length],now);
            warmNanos+=System.nanoTime()-start;
            if(next==current)warmHits++;
            assertSame(current,next);
        }
        assertEquals(0,coldHits);
        assertEquals(warmQueries,warmHits);
        System.out.println("IDENTITY_CACHE_AUDIT nodes=32 cold_queries="+coldQueries+
                " cold_hits="+coldHits+" cold_query_ns="+coldNanos+
                " warm_queries="+warmQueries+" warm_hits="+warmHits+
                " warm_query_ns="+warmNanos+" environment=robolectric_host");
    }
}
