package io.mrarm.irc.identity;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
/** Browser behavior tested against consolidated IEv2 values; graph blocks, pins, node pages and
 * reversible split semantics are intentionally absent under docs/tasks/IEv2.md §§13,16,20. */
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
    private void markInventoryReady() {
    }

    @Test public void consolidatedSearchIsNetworkScopedExactAndCaseMappingAware() {
        IdentityRecognition.Sample a=s("one","Alice[","abcdef","cloak.one","Acc[",now);
        IdentityRecognition.Sample b=s("one",IRCCaseMapping.ASCII,"Alice[","otherid","cloak.two","Acc[",now);
        IdentityRecognition.Sample c=s("two","Alice{","abcdef","cloak.one","acc{",now);
        IdentityRecognition.Sample d=s("one","Alice{extra","abcdef","cloak.three","other",now);
        write(a,b,c,d);
        IdentityArchive.ConsolidatedSearch page=archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,"alice[",true,0,50);
        assertEquals(1,page.identities.size());assertEquals("one",page.identities.get(0).network);
        assertEquals("alice[",page.identities.get(0).value(IdentityArchiveV2Schema.VALUE_NICK));
        assertEquals(3,archive.searchConsolidated(null,IdentityArchive.SearchField.NICK,"alice{",false,0,50).identities.size());
        assertEquals(3,archive.searchConsolidated(null,IdentityArchive.SearchField.IDENT,"abcdef",false,0,50).identities.size());
        assertEquals(2,archive.searchConsolidated(null,IdentityArchive.SearchField.HOST,"cloak.one",false,0,50).identities.size());
        assertEquals(1,archive.searchConsolidated("one",IdentityArchive.SearchField.ACCOUNT,"acc[",true,0,50).identities.size());
        assertTrue(archive.searchConsolidated(null,IdentityArchive.SearchField.NICK,"%",false,0,50).identities.isEmpty());
    }

    @Test public void consolidatedBrowserSearchShowsIdentityValuesAndManualRemoval() {
        IdentityRecognition.Sample first=s("one","Alice","abcdef","host-a","acct",now);
        IdentityRecognition.Sample bridge=s("one","Alice","abcdef","host-b","acct",now+1);
        write(first,bridge);
        long id=archive.findConsolidatedIdentity(first,now+1);
        IdentityArchive.ConsolidatedSearch result=archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,
                "ali*",false,0,10);
        assertEquals(1,result.identities.size());
        assertEquals(id,result.identities.get(0).id);
        assertEquals("alice",result.identities.get(0).value(IdentityArchiveV2Schema.VALUE_NICK));
        assertTrue(archive.removeConsolidatedValue(id,IdentityArchiveV2Schema.VALUE_IDENT,"abcdef"));
        assertTrue(archive.removeConsolidatedValue(id,IdentityArchiveV2Schema.VALUE_ACCOUNT,"acct"));
        assertTrue(archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,"Alice",false,0,10).identities.isEmpty());
    }

    @Test public void browserSearchFindsValuesDerivedOnlyFromRecognitionKeys() {
        String network="network:simosnap";
        String ident="gateway/ipv6/irccloud/resilienza";
        String host="gateway.example";
        String account="account-irccloud";
        IdentityRecognition.Sample before=s(network,"resilienza_out",ident,host,account,now)
                .withScope("test-session");
        IdentityRecognition.Sample after=s(network,"resilienza",ident,host,account,now)
                .withScope("test-session");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                before,after,IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));

        long identity=archive.findConsolidatedIdentity(after,now);
        assertTrue(identity>0);
        // Nick, ident, host and account are already represented by keys, so they
        // need not be duplicated in ie2_identity_values to remain browser-searchable.
        SQLiteDatabase db=SQLiteDatabase.openDatabase(new File(context.getNoBackupFilesDir(),
                "irc-identities.db").getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
        try(Cursor c=db.rawQuery("SELECT count(*) FROM ie2_identity_values v JOIN ie2_atoms a "
                +"ON a.id=v.value_id WHERE v.identity_id=? AND a.value IN(?,?,?,?,?)",
                new String[]{Long.toString(identity),"resilienza_out","resilienza",ident,host,account})) {
            assertTrue(c.moveToFirst());
            assertEquals(0,c.getInt(0));
        } finally {db.close();}

        assertSearchContains(identity,network,IdentityArchive.SearchField.NICK,"resilienza",true);
        assertSearchContains(identity,network,IdentityArchive.SearchField.NICK,"resilienza_out",true);
        assertSearchContains(identity,network,IdentityArchive.SearchField.IDENT,ident,true);
        assertSearchContains(identity,network,IdentityArchive.SearchField.HOST,host,true);
        assertSearchContains(identity,network,IdentityArchive.SearchField.ACCOUNT,account,true);
        assertSearchContains(identity,network,IdentityArchive.SearchField.NICK,"resilien*",false);
    }

    private void assertSearchContains(long identity,String network,IdentityArchive.SearchField field,
                                      String query,boolean exact) {
        IdentityArchive.ConsolidatedSearch result=archive.searchConsolidated(network,field,query,exact,0,10);
        assertEquals(query,1,result.identities.size());
        assertEquals(identity,result.identities.get(0).id);
    }

    @Test public void searchFiltersBeforePaginationAcrossOneThousandIdentities() {
        String network="network:simosnap";
        IdentityRecognition.Sample target=s(network,"resilienza","target-ident-0000",
                "target-0000.example","",now-2*DAY);
        List<IdentityRecognition.Event> events=new ArrayList<>();
        events.add(new IdentityRecognition.Event(target));
        for(int i=0;i<1000;i++) {
            String suffix=String.format(java.util.Locale.ROOT,"%04d",i);
            events.add(new IdentityRecognition.Event(s(network,"bulkNick"+suffix,
                    "bulkIdent"+suffix,"bulk"+suffix+".example","",now-DAY+i*1000L)));
        }
        for(int from=0;from<events.size();from+=IdentityArchive.BATCH_LIMIT) {
            int to=Math.min(events.size(),from+IdentityArchive.BATCH_LIMIT);
            assertTrue(archive.recordRecognitionBatch(new ArrayList<>(events.subList(from,to)),
                    IdentityArchive.generation()));
        }

        long targetId=archive.findConsolidatedIdentity(target,now);
        assertTrue(targetId>0);
        IdentityArchive.ConsolidatedSearch firstCandidatePage=archive.searchConsolidated(network,
                IdentityArchive.SearchField.ALL,"*",false,0,50);
        assertEquals(50,firstCandidatePage.identities.size());
        assertTrue(firstCandidatePage.more);
        for(IdentityArchive.ConsolidatedSnapshot row:firstCandidatePage.identities)
            assertNotEquals(targetId,row.id);

        IdentityArchive.ConsolidatedSearch allFields=archive.searchConsolidated(network,
                IdentityArchive.SearchField.ALL,"resilienza",false,0,50);
        assertEquals(1,allFields.identities.size());
        assertEquals(targetId,allFields.identities.get(0).id);
        IdentityArchive.ConsolidatedSearch nickOnly=archive.searchConsolidated(network,
                IdentityArchive.SearchField.NICK,"resilienza",false,0,50);
        assertEquals(1,nickOnly.identities.size());
        assertEquals(targetId,nickOnly.identities.get(0).id);
    }

    @Test public void consolidatedWildcardAndAllFieldsSearchRespectsExactness() {
        write(s("one","Marco123","ident-one","host.example","account",now),
              s("one","SuperMarco","other","literal_percent%","second",now));
        assertEquals(2,archive.searchConsolidated("one",IdentityArchive.SearchField.ALL,"marco",false,0,50).identities.size());
        assertEquals(1,archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,"marco*",false,0,50).identities.size());
        assertEquals(1,archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,"marco12?",false,0,50).identities.size());
        assertEquals(1,archive.searchConsolidated("one",IdentityArchive.SearchField.ALL,"ident-one",true,0,50).identities.size());
        assertTrue(archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,"marco",true,0,50).identities.isEmpty());
        assertTrue(archive.searchConsolidated("one",IdentityArchive.SearchField.ALL,"%",true,0,50).identities.isEmpty());
    }

    @Test public void pagesAreBoundedAndExcludeExpiredIe2EvidenceBeforePruning() {
        IdentityArchiveSettings.setRetentionDays(context,7);
        write(s("one","Alice","abcdef","old.example","acct",now-8*DAY));
        for(int i=0;i<5;i++)write(s("one","Alice","abcdef","host"+i,"acct",now+i));
        IdentityArchive.ConsolidatedSearch first=archive.searchConsolidated("one",IdentityArchive.SearchField.NICK,"alice",false,0,1);
        assertEquals(1,first.identities.size());assertFalse(first.more);
        assertEquals("alice",first.identities.get(0).value(IdentityArchiveV2Schema.VALUE_NICK));
        assertTrue(first.identities.get(0).lastSeen>=Math.max(0,(now-7*DAY)/1000));
    }

    @Test public void accountEvidenceExpiresWithoutPvtPinExtension() {
        IdentityArchiveSettings.setRetentionDays(context,7);
        IdentityRecognition.Sample old=s("one","Alice","abcdef","host.example","acct",now-6*DAY);write(old);
        long id=archive.findConsolidatedIdentity(old,now);assertTrue(id>0);
        assertEquals(1,archive.searchConsolidated("one",IdentityArchive.SearchField.ACCOUNT,"acct",false,0,10).identities.size());
        markInventoryReady();archive.maintain(now+2*DAY,true,false);
        assertFalse(archive.hasConsolidatedIdentity(id));
        assertTrue(archive.searchConsolidated("one",IdentityArchive.SearchField.ACCOUNT,"acct",false,0,10).identities.isEmpty());
    }

    @Test public void searchPagesContainEachConsolidatedIdentityOnce() {
        IdentityRecognition.Sample a=s("one","A","abcdef","one.example","acct",now);
        IdentityRecognition.Sample bridge=s("one","B","abcdef","two.example","acct",now+1);
        IdentityRecognition.Sample c=s("one","C","different","three.example","other",now+2);
        write(a,bridge,c);
        IdentityArchive.ConsolidatedSearch first=archive.searchConsolidated("one",IdentityArchive.SearchField.ALL,"*",false,0,1);
        IdentityArchive.ConsolidatedSearch second=archive.searchConsolidated("one",IdentityArchive.SearchField.ALL,"*",false,1,1);
        assertEquals(1,first.identities.size());assertTrue(first.more);assertEquals(1,second.identities.size());
        assertNotEquals(first.identities.get(0).id,second.identities.get(0).id);
        assertEquals(archive.findConsolidatedIdentity(a,now+2),archive.findConsolidatedIdentity(bridge,now+2));
        assertEquals(2,archive.searchConsolidated("one",IdentityArchive.SearchField.ALL,"*",false,0,10).identities.size());
    }

    @Test public void removedRecognitionValueIsNotRecreatedFromHistoricalEvidence() {
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host.example","acct",now);write(sample);
        long id=archive.findConsolidatedIdentity(sample,now);
        assertTrue(archive.removeConsolidatedValue(id,IdentityArchiveV2Schema.VALUE_IDENT,"abcdef"));
        archive.close();assertTrue(archive.hasConsolidatedIdentity(id));
        assertFalse(archive.consolidatedValues(id).stream().anyMatch(v->v.type==IdentityArchiveV2Schema.VALUE_IDENT));
        assertTrue(archive.findConsolidatedIdentity(sample,now)>0);
        assertFalse(archive.consolidatedValues(id).stream().anyMatch(v->v.type==IdentityArchiveV2Schema.VALUE_IDENT));
    }

    @Test public void manuallyRemovedIe2ValueStaysRemovedUntilNewObservation() {
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host.example","acct",now);write(sample);
        long id=archive.findConsolidatedIdentity(sample,now);assertTrue(id>0);
        assertTrue(archive.removeConsolidatedValue(id,IdentityArchiveV2Schema.VALUE_IDENT,"abcdef"));
        assertTrue(archive.consolidatedValues(id).stream().noneMatch(v->v.type==IdentityArchiveV2Schema.VALUE_IDENT));
        assertTrue(archive.findConsolidatedIdentity(sample,now)>0);
        assertTrue(archive.consolidatedValues(id).stream().noneMatch(v->v.type==IdentityArchiveV2Schema.VALUE_IDENT));
        write(s("one","Alice","abcdef","host.example","acct",now+1));
        assertTrue(archive.consolidatedValues(id).stream().anyMatch(v->v.type==IdentityArchiveV2Schema.VALUE_IDENT));
    }

    @Test public void hostRemovalDeletesDependentEvidenceWithoutSplittingIdentity() {
        IdentityRecognition.Sample first=s("one","Alice","abcdef","one.example","acct",now);
        IdentityRecognition.Sample second=s("one","Alice","abcdef","two.example","acct",now+1);write(first,second);
        long id=archive.findConsolidatedIdentity(first,now+1);assertEquals(id,archive.findConsolidatedIdentity(second,now+1));
        assertTrue(archive.removeConsolidatedValue(id,IdentityArchiveV2Schema.VALUE_HOST,"one.example"));
        assertTrue(archive.consolidatedValues(id).stream().noneMatch(v->v.type==IdentityArchiveV2Schema.VALUE_HOST&&v.value.equals("one.example")));
        assertEquals(id,archive.findConsolidatedIdentity(second,now+1));
        assertTrue(archive.consolidatedValues(id).stream().anyMatch(v->v.type==IdentityArchiveV2Schema.VALUE_HOST&&v.value.equals("two.example")));
    }

    @Test public void authenticatedAccountOnlyEvidenceCreatesNativeIdentityWithoutFabricatedMask() {
        IdentityRecognition.Sample account=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,"Nick",null,null,"acct",now);
        assertTrue(IdentityRecognition.keys(account).stream().anyMatch(k->k.kind==IdentityRecognition.Kind.ACCOUNT));
        write(account);
        long id=archive.findConsolidatedIdentity(account,now);assertTrue(id>0);
        IdentityArchive.ConsolidatedSnapshot snapshot=archive.readConsolidatedIdentity(id);
        assertEquals("acct",snapshot.value(IdentityArchiveV2Schema.VALUE_ACCOUNT));
        assertEquals("",snapshot.value(IdentityArchiveV2Schema.VALUE_IDENT));
        assertEquals("",snapshot.value(IdentityArchiveV2Schema.VALUE_HOST));
    }

    @Test public void noArchiveIsNotCreatedBySearch() {
        archive.clear();
        assertFalse(IdentityArchive.exists(context));
        assertTrue(archive.searchConsolidated(null,IdentityArchive.SearchField.NICK,"Alice",false,0,50).identities.isEmpty());
        assertTrue(archive.searchConsolidated(null,IdentityArchive.SearchField.ACCOUNT,"account",false,0,50).identities.isEmpty());
        assertFalse(IdentityArchive.exists(context));
    }
}
