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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityArchiveBrowserTest {
    private static final long DAY=86_400_000L;
    private Context context;
    private IdentityArchive archive;
    private long now;

    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        archive=new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);
        IdentityArchiveSettings.setRetentionDays(context,30);
        IdentityArchiveSettings.setExpiryDays(context,30);
        now=System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION)
                .remove(IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }
    private IdentityRecognition.Sample s(String network,IRCCaseMapping mapping,String nick,String ident,
                                         String host,String account,long at) {
        return new IdentityRecognition.Sample(network,mapping,nick,ident,host,account,at);
    }
    private IdentityRecognition.Sample s(String network,String nick,String ident,String host,String account,long at) {
        return s(network,IRCCaseMapping.RFC1459,nick,ident,host,account,at);
    }
    private void write(IdentityRecognition.Sample... samples) {
        List<IdentityRecognition.Event> events=new ArrayList<>();
        for(IdentityRecognition.Sample sample:samples)events.add(new IdentityRecognition.Event(sample));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
    }
    private IdentityArchive.SearchPage search(String network,IdentityArchive.SearchField field,String q,
                                               long at,int offset,int limit) {
        return archive.searchLocal(network,field,q,at,offset,limit);
    }
    private void markInventoryReady() {
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
    }

    @Test public void searchIsLocalExactScopedAndCaseMappingAware() {
        IdentityRecognition.Sample a=s("one","Alice[","abcdef","Cloak.One","Acc[",now);
        IdentityRecognition.Sample b=s("one",IRCCaseMapping.ASCII,"Alice[","otherid","cloak.two","Acc[",now);
        IdentityRecognition.Sample c=s("two","Alice{","abcdef","Cloak.One","acc{",now);
        IdentityRecognition.Sample d=s("one","Alice{extra","abcdef","cloak.three","other",now);
        write(a,b,c,d);
        IdentityArchive.SearchPage page=search("one",IdentityArchive.SearchField.NICK,"aLiCe{",now,0,50);
        assertEquals(1,page.observations.size());
        assertEquals(archive.findObservationNode(a),page.observations.get(0).id);
        assertEquals("Alice[",page.observations.get(0).mask.nick);
        assertEquals(2,search(null,IdentityArchive.SearchField.NICK,"alice{",now,0,50).observations.size());
        assertEquals(3,search(null,IdentityArchive.SearchField.IDENT,"ABCDEF",now,0,50).observations.size());
        assertEquals(2,search(null,IdentityArchive.SearchField.HOST,"cloak.one",now,0,50).observations.size());
        page=search("one",IdentityArchive.SearchField.ACCOUNT,"acc{",now,0,50);
        assertEquals(1,page.observations.size());
        assertEquals(1,page.accounts.size());
        assertEquals("acc{",page.accounts.get(0).account);
        assertTrue(search(null,IdentityArchive.SearchField.NICK,"Alice",now,0,50).observations.isEmpty());
        assertTrue(search(null,IdentityArchive.SearchField.NICK,"%",now,0,50).observations.isEmpty());
    }

    @Test public void wildcardAndAllFieldsSearchRespectsExactAndLiteralSqlWildcards() {
        write(s("one","Marco123","ident-one","host.example","account",now),
              s("one","SuperMarco","other","literal_percent%","second",now));
        assertEquals(2,archive.searchLocal("one",IdentityArchive.SearchField.ALL,"marco",now,0,50,false,true).observations.size());
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"marco*",now,0,50,true,true).observations.size());
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"marco12?",now,0,50,true,true).observations.size());
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.ALL,"ident-one",now,0,50,true,true).observations.size());
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.HOST,"%",now,0,50,false,true).observations.size());
        assertEquals(0,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"marco",now,0,50,true,true).observations.size());
    }

    @Test public void pagesAreBoundedAndDoNotIncludeExpiredMasksBeforePruning() {
        IdentityRecognition.Sample old=s("one","Alice","abcdef","hostold","acct",now-20*DAY);
        write(old);
        IdentityRecognition.Sample[] recent=new IdentityRecognition.Sample[5];
        for(int i=0;i<recent.length;i++)recent[i]=s("one","Alice","abcdef","host"+i,"acct",now+i);
        write(recent);
        long future=now+11*DAY;
        IdentityArchive.SearchPage first=search("one",IdentityArchive.SearchField.NICK,"Alice",future,0,3);
        IdentityArchive.SearchPage next=search("one",IdentityArchive.SearchField.NICK,"Alice",future,3,3);
        assertEquals(3,first.observations.size());assertTrue(first.more);
        assertEquals(2,next.observations.size());assertFalse(next.more);
        java.util.Set<Long> ids=new java.util.HashSet<>();
        for(IdentityArchive.SearchHit hit:first.observations)assertTrue(ids.add(hit.id));
        for(IdentityArchive.SearchHit hit:next.observations)assertTrue(ids.add(hit.id));
        assertFalse(ids.contains(archive.findObservationNode(old)));
        IdentityArchive.SearchPage after=search("one",IdentityArchive.SearchField.ACCOUNT,"acct",now+31*DAY,0,50);
        assertTrue(after.observations.isEmpty());
        assertEquals(1,after.accounts.size());
        markInventoryReady(); archive.maintain(now+31*DAY,true);
        // Unpinned accounts now expire with the ordinary archive retention.
        assertTrue(search("one",IdentityArchive.SearchField.ACCOUNT,"acct",now+31*DAY,0,50).accounts.isEmpty());
        assertNull(archive.readAccountAnchor(after.accounts.get(0).id));
    }

    @Test public void pinnedAccountObservationRemainsSearchableAndEditableAfterExpiry() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        write(a);
        long id=archive.findObservationNode(a),g=IdentityArchive.generation();
        long account=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/account/"+account);
        long later=now+31*DAY;
        markInventoryReady(); archive.maintain(later,true);
        assertTrue(archive.retained(id));
        assertEquals(id,search("one",IdentityArchive.SearchField.HOST,"host",later,0,50).observations.get(0).id);
        IdentityArchive.Membership key=archive.inspectMemberships(id,later,128).rows.stream()
                .filter(m->"NICK_IDENT".equals(m.kind)).findFirst().get();
        assertTrue(archive.setMembershipBlocked(key,g,later,true));
        archive.reconcilePrivateOwners("server",Collections.emptySet());
        markInventoryReady(); archive.maintain(later,true);
        assertFalse(archive.retained(id));
        assertTrue(search("one",IdentityArchive.SearchField.HOST,"host",later,0,50).observations.isEmpty());
    }

    @Test public void groupedSearchUsesActiveIdentityComponentsAcrossPages() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","",now+1);
        IdentityRecognition.Sample c=s("two","Alice","abcdef","host3","",now+2);
        write(a,b,c);
        IdentityArchive.GroupPage first=archive.searchGrouped(null,IdentityArchive.SearchField.NICK,"Alice",now+3,0,1,true);
        IdentityArchive.GroupPage second=archive.searchGrouped(null,IdentityArchive.SearchField.NICK,"Alice",now+3,1,1,true);
        assertEquals(1,first.groups.size());assertTrue(first.more);
        assertEquals(1,second.groups.size());assertFalse(second.more);
        assertNotEquals(first.groups.get(0).network,second.groups.get(0).network);
        IdentityArchive.IdentityGroup sameNetwork="one".equals(first.groups.get(0).network)?first.groups.get(0):second.groups.get(0);
        java.util.Set<String> hosts=new java.util.HashSet<>();
        for(IdentityArchive.Mask mask:sameNetwork.observations)hosts.add(mask.host);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("host1","host2")),hosts);
        long node=archive.findObservationNode(a);
        IdentityArchive.Membership key=archive.inspectMemberships(node,now+3,128).rows.stream()
                .filter(m->"NICK_IDENT".equals(m.kind)).findFirst().get();
        assertTrue(archive.setMembershipBlocked(key,IdentityArchive.generation(),now+3,true));
        assertEquals(2,archive.searchGrouped("one",IdentityArchive.SearchField.NICK,"Alice",now+3,0,10,true).groups.size());
    }

    @Test public void parameterExclusionsSurviveReopenAndOverlappingRestoration(){
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","",now);
        write(a,b);
        long id=archive.findObservationNode(a),g=IdentityArchive.generation();
        List<IdentityArchive.Parameter> p=archive.parameters(id,now,0,50);
        boolean[] blocked=new boolean[p.size()];
        for(int i=0;i<p.size();i++)blocked[i]=p.get(i).field==0||p.get(i).field==1;
        assertTrue(archive.setParameters(id,g,p,blocked));
        assertEquals(Collections.singletonList(id),archive.related(id,now,50).ids);
        archive.close();write(a,b);
        assertEquals(Collections.singletonList(id),archive.related(id,now,50).ids);
        p=archive.parameters(id,now,0,50);blocked=new boolean[p.size()];
        for(int i=0;i<p.size();i++)blocked[i]=p.get(i).field==1;
        assertTrue(archive.setParameters(id,g,p,blocked));
        assertEquals(Collections.singletonList(id),archive.related(id,now,50).ids);
        p=archive.parameters(id,now,0,50);
        assertTrue(archive.setParameters(id,g,p,new boolean[p.size()]));
        assertEquals(2,archive.related(id,now,50).ids.size());
    }

    @Test public void excludedEvidenceCanBeRestoredWithoutRecreatingExpiredNodes() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","",now);
        write(a,b);
        long ai=archive.findObservationNode(a);
        long g=IdentityArchive.generation();
        IdentityArchive.Membership key=archive.inspectMemberships(ai,now,128).rows.stream()
                .filter(m->"NICK_IDENT".equals(m.kind)).findFirst().get();
        assertEquals("alice + abcdef",IdentityArchive.describeKey(key.kind,key.key));
        assertTrue(archive.setMembershipBlocked(key,g,now,true));
        assertEquals(Collections.singletonList(ai),archive.related(ai,now,128).ids);
        assertFalse(archive.setMembershipBlocked(key,g,now,true)); // stale blocked state
        IdentityArchive.Membership blocked=archive.inspectMemberships(ai,now,128).rows.stream()
                .filter(m->"NICK_IDENT".equals(m.kind)).findFirst().get();
        assertTrue(blocked.blocked);
        assertTrue(archive.setMembershipBlocked(blocked,g,now,false));
        assertEquals(2,archive.related(ai,now,128).ids.size());
        assertFalse(archive.setMembershipBlocked(key,g,now+31*DAY,true));
        assertTrue(archive.inspectMemberships(ai,now+31*DAY,128).rows.isEmpty());
        archive.clear();
        write(a,b);
        assertFalse(archive.setMembershipBlocked(key,g,now,true));
        assertEquals(2,archive.related(archive.findObservationNode(a),now,128).ids.size());
    }

    @Test public void explicitHostTransitionsAreIndependentlyEditableAndBounded() {
        IdentityRecognition.Sample a=s("one","Guest1","guest","localhost",null,now);
        IdentityRecognition.Sample b=s("one","Guest1","guest","0.0.0.0",null,now);
        IdentityRecognition.Sample c=s("one","Guest1","guest","127.0.0.1",null,now);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(
                new IdentityRecognition.Event(a,b,IdentityRecognition.Kind.CHGHOST),
                new IdentityRecognition.Event(a,c,IdentityRecognition.Kind.CHGHOST)),IdentityArchive.generation()));
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b);
        IdentityArchive.MembershipPage page=archive.inspectMemberships(ai,now,1);
        assertFalse(page.complete);assertEquals(1,page.rows.size());
        IdentityArchive.Membership edge=archive.inspectMemberships(ai,now,128).rows.stream()
                .filter(m->m.other==bi).findFirst().get();
        long g=IdentityArchive.generation();
        assertTrue(archive.setMembershipBlocked(edge,g,now,true));
        assertEquals(2,archive.related(ai,now,128).ids.size());
        IdentityArchive.Membership reverse=archive.inspectMemberships(bi,now,128).rows.get(0);
        assertTrue(reverse.blocked);assertEquals(ai,reverse.other);
        assertTrue(archive.setMembershipBlocked(reverse,g,now,false));
        assertEquals(3,archive.related(ai,now,128).ids.size());
    }

    @Test public void incompleteAccountEvidenceDoesNotCreateTechnicalNode() {
        IdentityRecognition.Sample incomplete=s("one","Alice",null,null,"acct",now);
        write(incomplete);
        assertEquals(0,archive.findObservationNode(incomplete));
        assertTrue(search("one",IdentityArchive.SearchField.NICK,"Alice",now,0,50).observations.isEmpty());
        IdentityArchive.SearchPage page=search("one",IdentityArchive.SearchField.ACCOUNT,"acct",now,0,50);
        assertTrue(page.observations.isEmpty());
        assertEquals(1,page.accounts.size());
        IdentityRecognition.Sample full=s("one","Alice","abcdef","host","acct",now+1);
        write(full);
        assertEquals(1,search("one",IdentityArchive.SearchField.NICK,"Alice",now+1,0,50).observations.size());
        assertEquals(page.accounts.get(0).id,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id);
    }

    @Test public void noArchiveIsNotCreatedBySearch() {
        archive.clear();
        assertFalse(IdentityArchive.exists(context));
        assertTrue(search(null,IdentityArchive.SearchField.NICK,"Alice",now,0,50).observations.isEmpty());
        assertTrue(search(null,IdentityArchive.SearchField.ACCOUNT,"account",now,0,50).accounts.isEmpty());
        assertFalse(IdentityArchive.exists(context));
    }
}
