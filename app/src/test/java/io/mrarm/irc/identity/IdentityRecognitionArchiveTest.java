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
    @Test public void sharedKeyExpandsOnceInsteadOfQuadraticPairs() {
        // A 128-node account clique previously exhausted the 4096-evidence budget.
        // Use distinct masks and generic idents to isolate the account key.
        IdentityRecognition.Sample[] samples=new IdentityRecognition.Sample[128];
        for(int i=0;i<samples.length;i++)
            samples[i]=s("one","Nick"+i,"guest","host"+i,"sharedAccount",now);
        write(samples);
        long root=archive.findObservationNode(samples[0]);
        IdentityArchive.Candidates result=archive.related(root,now,512);
        assertTrue(result.complete);
        assertEquals(128,result.ids.size());
        assertEquals(127,result.evidence.size());
        assertTrue(result.evidence.stream().allMatch(e->"ACCOUNT".equals(e.kind)));
        archive.suppressKey(root,"ACCOUNT",result.evidence.get(0).key,true);
        assertEquals(1,archive.related(root,now,512).ids.size());
        assertEquals(127,archive.related(archive.findObservationNode(samples[1]),now,512).ids.size());
    }

    @Test public void sharedKeyOverNodeLimitIsExplicitlyIncomplete() {
        IdentityRecognition.Sample[] samples=new IdentityRecognition.Sample[65];
        for(int i=0;i<samples.length;i++)
            samples[i]=s("one","Nick"+i,"guest","host"+i,"sharedAccount",now);
        write(samples);
        IdentityArchive.Candidates result=archive.related(archive.findObservationNode(samples[0]),now,64);
        assertFalse(result.complete);
        assertEquals(64,result.ids.size());
    }

    @Test public void upgradeFromV2RetainsNodesAndRecognitionEvidence() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","account1",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","account2",now);
        write(a,b);
        long root=archive.findObservationNode(a);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP INDEX recognition_lookup");
            db.execSQL("CREATE INDEX recognition_lookup ON recognition_keys(kind,key_atom,last_seen)");
            db.setVersion(2);
        }
        assertEquals(root,archive.findObservationNode(a));
        assertEquals(2,archive.related(root,now,512).ids.size());
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(3,db.getVersion());
            try(android.database.Cursor cursor=db.rawQuery("PRAGMA index_info(recognition_lookup)",null)) {
                assertEquals(2,cursor.getCount());
            }
        }
    }

}
