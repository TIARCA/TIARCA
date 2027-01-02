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
    @Test public void oversizedMergedIdentityExportsOnlyVerifiedSender() {
        java.util.List<IdentityRecognition.Event> events = new java.util.ArrayList<>();
        for (int i=0;i<65;i++) events.add(new IdentityRecognition.Event(
                observation(NET,"Nick"+i,"guest","host"+i,"sharedAccount")));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(observation(NET,"Nick0","guest","host0","sharedAccount"),now);
        assertTrue(id>0);
        String[] wire=resolveObserved(new LuaArchiveIdentity(),context,capture("guest","host0","sharedAccount"),"Nick0",now/1000).split("\\|",-1);
        assertEquals(Long.toString(id),wire[4]);
        assertEquals("4",wire[5]);
        assertEquals(Long.toString(id),wire[6]);
        assertEquals(Collections.singletonList(id),LuaArchiveIdentity.fullInfractionNodes(context,String.join("|",wire)));
    }
    @Test public void permanentMergeKeepsOneModerationIdentityAcrossManyObservations() {
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        for(int i=0;i<270;i++)events.add(new IdentityRecognition.Event(
                observation(NET,"Many"+i,"guest","host"+i,"largeAccount")));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long canonical=archive.findConsolidatedIdentity(observation(NET,"Many0","guest","host0","largeAccount"),now);
        assertTrue(canonical>0);
        for(int i=1;i<270;i++)assertEquals(canonical,archive.findConsolidatedIdentity(
                observation(NET,"Many"+i,"guest","host"+i,"largeAccount"),now));
        String wire=resolveObserved(new LuaArchiveIdentity(),context,capture("guest","host0","largeAccount"),"Many0",now/1000);
        assertEquals(Collections.singletonList(canonical),LuaArchiveIdentity.fullInfractionNodes(context,wire));
        assertTrue(LuaArchiveIdentity.diagnosticAliases(context,wire,"Many0",512).size()>=269);
    }
    @Test public void ie2MergeIsPermanentAndNewEvidenceDoesNotSplitIdentity() {
        IdentityRecognition.Sample a=observation(NET,"CacheA","abcdef","same.example","");
        IdentityRecognition.Sample b=observation(NET,"CacheB","abcdef","same.example","");
        long g=IdentityArchive.generation();
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),new IdentityRecognition.Event(b)),g));
        long first=archive.findConsolidatedIdentity(a,now),second=archive.findConsolidatedIdentity(b,now);
        assertTrue(first>0);assertEquals(first,second);
        IdentityRecognition.Sample c=observation(NET,"CacheC","abcdef","same.example","");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(c)),g));
        assertEquals(first,archive.findConsolidatedIdentity(c,now));
        assertEquals(first,archive.canonicalConsolidatedIdentity(second));
        java.util.List<String> nicks=new java.util.ArrayList<>();
        for(IdentityArchive.ConsolidatedValue value:archive.consolidatedValues(first))
            if(value.type==io.mrarm.irc.identity.IdentityArchiveV2Schema.VALUE_NICK)nicks.add(value.value);
        assertTrue(nicks.containsAll(Arrays.asList("cachea","cacheb","cachec")));
    }

    @Test public void expiredEvidenceDoesNotRebindUntilFreshObservation() {
        IdentityArchiveSettings.setRetentionDays(context,7);
        long day=86400000L,old=now-6*day,g=IdentityArchive.generation();
        IdentityRecognition.Sample a=new IdentityRecognition.Sample(NET,MAPPING,"CacheA","abcdef","same.example","",old);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample(NET,MAPPING,"CacheB","abcdef","same.example","",old);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),new IdentityRecognition.Event(b)),g));
        long first=archive.findConsolidatedIdentity(a,now);assertTrue(first>0);
        assertEquals(first,archive.findConsolidatedIdentity(b,now));
        IdentityRecognition.Sample freshA=new IdentityRecognition.Sample(NET,MAPPING,"CacheA","abcdef","same.example","",now+2*day);
        assertEquals(0,archive.findConsolidatedIdentity(freshA,now+2*day));
        archive.maintain(now+2*day,true,false);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(freshA)),g));
        long revived=archive.findConsolidatedIdentity(freshA,now+2*day);
        assertTrue(revived>0);assertNotEquals(first,revived);
    }

    @Test public void consolidatedIdentityUsesOrEvidenceAndSeparatesNetworks() {
        IdentityRecognition.Sample a=observation(NET,"Alice","abcde","same.example","acct");
        IdentityRecognition.Sample b=observation(NET,"Alice2","abcde","same.example","");
        IdentityRecognition.Sample foreign=observation("endpoint:other","Alice","abcde","same.example","acct");
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),new IdentityRecognition.Event(b),
                new IdentityRecognition.Event(foreign)),IdentityArchive.generation()));
        long aId=archive.findConsolidatedIdentity(a,now),bId=archive.findConsolidatedIdentity(b,now);
        assertTrue(aId>0);assertEquals(aId,bId);
        assertNotEquals(aId,archive.findConsolidatedIdentity(foreign,now));
        String wire=resolveObserved(new LuaArchiveIdentity(),context,capture("abcde","same.example","acct"),"Alice",now/1000);
        assertEquals(Long.toString(aId),wire.split("\\|",-1)[4]);
        assertEquals(Collections.singletonList(aId),LuaArchiveIdentity.fullInfractionNodes(context,wire));
    }
    @Test public void nativeNamespaceSurvivesReopenButNotClear() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] captured=capture("abcde","same.example","acct");
        assertFalse(IdentityArchive.exists(context));
        String first=resolveObserved(bridge,context,captured,"Alice",now/1000);
        String[] initial=first.split("\\|",-1);
        assertEquals(7,initial.length);assertEquals("native",initial[0]);assertEquals(36,initial[3].length());
        assertEquals("4",initial[5]);assertEquals(initial[4],initial[6]);
        assertTrue(LuaArchiveIdentity.currentNative(context,first));
        archive.close();assertEquals(initial[3],archive.archiveInstance());
        assertTrue(archive.hasConsolidatedIdentity(Long.parseLong(initial[4])));
        assertTrue(archive.clear());assertFalse(LuaArchiveIdentity.currentNative(context,first));
        assertEquals("0",resolveObserved(bridge,context,captured,"Alice",now/1000).split("\\|",-1)[4]);
        String recreated=resolveObserved(bridge,context,capture("abcde","same.example","acct"),"Alice",now/1000);
        assertNotEquals(initial[3],recreated.split("\\|",-1)[3]);
    }

    @Test public void nativeBridgeUsesOneAnchorAcrossDifferentConnectionScopes() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] unknown=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","",""},NET,MAPPING,"transport:1");
        String[] known=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","acct",""},NET,MAPPING,"transport:2");
        String first=resolveObserved(bridge,context,unknown,"Alice",now/1000);
        String second=resolveObserved(bridge,context,known,"Alice",now/1000);
        assertNotEquals("0",first.split("\\|",-1)[4]);
        assertEquals(first.split("\\|",-1)[4],second.split("\\|",-1)[4]);
        assertEquals("4",second.split("\\|",-1)[5]);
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

    @Test public void liveModerationRefreshesExactIdentityWithoutPassiveCollection() {
        IdentityArchiveSettings.setEnabled(context,false);
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=new IdentityRecognition.Sample(NET,MAPPING,"Alice","abcde","same.example","acct",now-120_000L);
        assertTrue(archive.recordLiveRecognition(new IdentityRecognition.Event(first),g));
        long id=archive.findConsolidatedIdentity(first,now);assertTrue(id>0);
        String wire=resolveObserved(new LuaArchiveIdentity(),context,capture("abcde","same.example","acct"),"Alice",now/1000);
        assertEquals(Long.toString(id),wire.split("\\|",-1)[4]);
        assertEquals(id,archive.findConsolidatedIdentity(first,now));
        assertTrue(archive.consolidatedValues(id).stream().anyMatch(v->v.type==4&&v.value.equals("acct")));
    }

    @Test public void durableAnchorSurvivesOldEventAndNeverRebindsToReusedNickname() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();String[] captured=capture("original","one.example","oldAccount");
        long old=now-600_000L;String anchor=bridge.anchor(context,captured,"Alice",old,old/1000);
        String node=anchor.split("\\|",-1)[4];assertNotEquals("0",node);
        String other=resolveObserved(bridge,context,capture("different","two.example","newAccount"),"Alice",now/1000);
        assertNotEquals(node,other.split("\\|",-1)[4]);
        assertEquals(node,bridge.resolveQueued(context,anchor).split("\\|",-1)[4]);
        String[] reused=capture("different","two.example","newAccount");
        String newer=resolveObserved(bridge,context,reused,"Alice",now/1000);
        assertNotEquals(node,newer.split("\\|",-1)[4]);
        assertEquals("0",bridge.anchor(context,captured,"Alice",old,old/1000+301).split("\\|",-1)[4]);
        archive.clear();assertEquals("0",bridge.resolveQueued(context,anchor).split("\\|",-1)[4]);
    }

    @Test public void queuedAnchorFailsClosedAfterArchiveRevisionChanges() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String anchor=bridge.anchor(context,capture("abcde","same.example","acct"),"Alice",now,now/1000);
        assertNotEquals("0",anchor.split("\\|",-1)[4]);
        assertEquals(anchor.split("\\|",-1)[4],bridge.resolveQueued(context,anchor).split("\\|",-1)[4]);
        assertTrue(archive.clear());
        assertEquals("0",bridge.resolveQueued(context,anchor).split("\\|",-1)[4]);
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
    @Test public void auditConsolidatedIdentityWorkload() {
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        java.util.List<IdentityRecognition.Sample> samples=new java.util.ArrayList<>();
        for(int i=0;i<32;i++) {IdentityRecognition.Sample sample=observation(NET,"AuditNick"+i,"guest","host"+i,"auditAccount");samples.add(sample);events.add(new IdentityRecognition.Event(sample));}
        long observationStart=System.nanoTime();
        boolean recorded=archive.recordRecognitionBatch(events,IdentityArchive.generation());
        long observationNanos=System.nanoTime()-observationStart;
        assertTrue(recorded);
        long resolutionStart=System.nanoTime();
        long canonical=archive.findConsolidatedIdentity(samples.get(0),now);assertTrue(canonical>0);
        for(IdentityRecognition.Sample sample:samples)assertEquals(canonical,archive.findConsolidatedIdentity(sample,now));
        long resolutionNanos=System.nanoTime()-resolutionStart;
        java.util.Set<String> nicks=new java.util.HashSet<>();
        for(IdentityArchive.ConsolidatedValue value:archive.consolidatedValues(canonical))
            if(value.type==io.mrarm.irc.identity.IdentityArchiveV2Schema.VALUE_NICK)nicks.add(value.value);
        assertEquals(32,nicks.size());
        System.out.println("IDENTITY_IEV2_AUDIT samples="+samples.size()+" canonical_identities=1 nick_values="+nicks.size()+
                " observation_batch_ns="+observationNanos+" resolution_batch_ns="+resolutionNanos+
                " engine=IEv2 environment=robolectric_host");
    }
    @Test public void diagnosticAliasesComeFromCurrentConsolidatedIdentityValues() {
        IdentityRecognition.Sample current=observation(NET,"Current", "abcde","current.example","acct");
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();events.add(new IdentityRecognition.Event(current));
        for(int i=0;i<12;i++)events.add(new IdentityRecognition.Event(observation(NET,"Former"+i,"abcde","host"+i,"acct")));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(current,now);assertTrue(id>0);
        String wire=resolveObserved(new LuaArchiveIdentity(),context,capture("abcde","current.example","acct"),"Current",now/1000);
        java.util.List<String> aliases=LuaArchiveIdentity.diagnosticAliases(context,wire,"Current",512);
        assertEquals(12,aliases.size());
        for(int n=0;n<12;n++)assertTrue(aliases.contains("former"+n));
        assertTrue(archive.hasConsolidatedIdentity(id));
    }

}
