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
        long oldNode=archive.findObservationNode(a);
        assertNotNull(candidates.accountAnchor);
        assertEquals("account1",candidates.accountAnchor.account);
        assertFalse(candidates.ids.contains(oldNode));
        archive.maintain(future,true);
        assertEquals(1,archive.related(archive.findObservationNode(b),future,32).ids.size());
        assertNull(archive.readIdentity(oldNode));
        assertEquals(candidates.accountAnchor.id,archive.findCandidates(query,32).accountAnchor.id);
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

    private long legacyAtom(android.database.sqlite.SQLiteDatabase db,String value) {
        db.execSQL("INSERT OR IGNORE INTO atoms(value) VALUES(?)",new Object[]{value});
        try(android.database.Cursor c=db.rawQuery("SELECT id FROM atoms WHERE value=?",new String[]{value})) {
            assertTrue(c.moveToFirst());
            return c.getLong(0);
        }
    }

    /** Rebuild only the recognition tables using the real v2/v3 DDL.
     * Common masks, account records, identity IDs and explicit links stay in place.
     */
    private void legacyFixture(int version, IdentityRecognition.Sample[] samples,long[] ids) {
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE identity_aliases");
            db.execSQL("DROP TABLE private_query_accounts");
            db.execSQL("DROP TABLE account_anchors");
            db.execSQL("DROP TABLE observed_nodes");
            db.execSQL("DROP TABLE recognition_keys");
            db.execSQL("DROP TABLE recognition_dates");
            db.execSQL("CREATE TABLE observed_nodes(identity_id INTEGER PRIMARY KEY REFERENCES identities(id) ON DELETE CASCADE,"
                    + "tuple INTEGER NOT NULL REFERENCES atoms(id),last_seen INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX observed_nodes_lookup ON observed_nodes(tuple,last_seen)");
            db.execSQL("CREATE TABLE recognition_keys(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "kind TEXT NOT NULL,key_atom INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,"
                    + "last_seen INTEGER NOT NULL,blocked INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(identity_id,kind,key_atom)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX recognition_lookup ON recognition_keys(kind,key_atom"
                    +(version==2?",last_seen":"")+")");
            db.execSQL("CREATE INDEX recognition_expiry ON recognition_keys(last_seen)");
            for(int j=0;j<samples.length;j++) {
                IdentityRecognition.Sample s=samples[j];
                db.execSQL("INSERT INTO observed_nodes VALUES(?,?,?)",
                        new Object[]{ids[j],legacyAtom(db,s.tuple()),s.at});
                for(IdentityRecognition.Key key:IdentityRecognition.keys(s)) {
                    // Preserve a previously rejected key membership as well as raw dates.
                    int blocked=j==0&&key.kind==IdentityRecognition.Kind.NICK_IDENT?1:0;
                    db.execSQL("INSERT INTO recognition_keys VALUES(?,?,?,?,?,?)",
                            new Object[]{ids[j],key.kind.name(),legacyAtom(db,key.value),s.at,s.at,blocked});
                }
            }
            db.setVersion(version);
        }
    }

    @Test public void upgradeFromV2AndV3RetainsNodesDatesAndSuppressedEvidence() {
        for(int version:new int[]{2,3}) {
            assertTrue(archive.clear());
            String net=IdentityRecognition.SIMOSNAP;
            IdentityRecognition.Sample a=s(net,"Alice[","abcdef","SimosNap-a.x.y.IP","account1",now-1000);
            IdentityRecognition.Sample b=s(net,"Alice[","abcdef","SimosNap-b.z.w.IP","account2",now);
            IdentityRecognition.Sample c=s(net,"Carol","otherid","SimosNap-c.foo.provider.net","account1",now);
            IdentityRecognition.Sample g1=s(net,"Guest1","guest","localhost",null,now);
            IdentityRecognition.Sample g2=s(net,"Guest2","guest","localhost",null,now);
            write(a,b,c);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(g1,g2,
                    IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
            IdentityRecognition.Sample[] samples={a,b,c,g1,g2};
            long[] ids=new long[samples.length];
            for(int i=0;i<ids.length;i++) {
                ids[i]=archive.findObservationNode(samples[i]);
                assertTrue(ids[i]>0);
            }
            String blockedKey=IdentityRecognition.keys(a).stream()
                    .filter(k->k.kind==IdentityRecognition.Kind.NICK_IDENT).findFirst().get().value;
            legacyFixture(version,samples,ids);
            for(int i=0;i<ids.length;i++)assertEquals(ids[i],archive.findObservationNode(samples[i]));
            IdentityArchive.AccountAnchor migrated=archive.findAccountAnchor(net,IRCCaseMapping.RFC1459,"ACCOUNT1");
            assertNotNull(migrated);
            assertEquals(now-1000,migrated.firstSeen);
            assertEquals(now,migrated.lastSeen);
            assertEquals(now-1000,archive.readIdentity(ids[0]).masks.get(0).firstSeen);
            assertEquals(2,archive.related(ids[0],now,512).ids.size());
            assertEquals(2,archive.related(ids[3],now,512).ids.size());
            archive.suppressKey(ids[0],"NICK_IDENT",blockedKey,false);
            assertEquals(3,archive.related(ids[0],now,512).ids.size());
            assertTrue(archive.related(ids[0],now,512).evidence.stream()
                    .anyMatch(e->e.kind.equals("NICK_IDENT")&&e.key.equals(blockedKey)&&e.lastSeen==now-1000));
            write(a);
            archive.close();
            java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
                assertEquals(10,db.getVersion());
                try(android.database.Cursor cur=db.rawQuery("PRAGMA index_info(recognition_lookup)",null)) {
                    assertEquals(4,cur.getCount());
                }
                try(android.database.Cursor cur=db.rawQuery("SELECT count(*) FROM recognition_dates",null)) {
                    assertTrue(cur.moveToFirst());
                    assertEquals(3,cur.getInt(0));
                }
                try(android.database.Cursor cur=db.rawQuery("PRAGMA foreign_key_check",null)) {
                    assertFalse(cur.moveToFirst());
                }
            }
        }
    }

    @Test public void upgradeFromV1PreservesRawObservations() {
        long id=archive.createIdentity("one",now);
        assertTrue(archive.recordBatch(Collections.singletonList(new IdentityArchive.Observation(
                id,"Alice","abcdef","host","account",now))));
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE private_query_accounts");
            db.execSQL("DROP TABLE account_anchors");
            db.execSQL("DROP TABLE observed_nodes");
            db.execSQL("DROP TABLE recognition_keys");
            db.execSQL("DROP TABLE recognition_dates");
            db.execSQL("DROP TABLE identity_links");
            db.setVersion(1);
        }
        assertEquals(id,archive.readIdentity(id).id);
        assertEquals("Alice",archive.readIdentity(id).masks.get(0).nick);
        assertEquals(Collections.singletonList(id),archive.findAccount("one","account",0,10));
        assertNotNull(archive.findAccountAnchor("one",null,"account"));
        assertNull(archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"account"));
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host","account",now);
        write(sample);
        assertTrue(archive.findObservationNode(sample)>0);
    }

    @Test public void liveSegmentKeepsNickAndAccountHistoryWithIndependentExpiry() {
        long day=86400000L,old=now-20*day;
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host",null,old,"live:1");
        IdentityRecognition.Sample login=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","acct",old,"live:1");
        IdentityRecognition.Sample renamed=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Bob","abcdef","host","acct",now,"live:1");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(a,login,
                IdentityRecognition.Kind.ACCOUNT_CHANGE)),IdentityArchive.generation()));
        long id=archive.findObservationNode(a);
        assertTrue(id>0);assertEquals(id,archive.findObservationNode(login));
        IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","acct",now,"live:1");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,renamed,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        assertEquals(id,archive.findObservationNode(renamed));
        assertEquals(2,archive.readSessionEvents(id,now,32).size());
        assertEquals(1,archive.readMasks(id,0,50).size());
        assertEquals("Bob",archive.readMasks(id,0,50).get(0).nick);
        assertEquals(id,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Alice",now,0,50).observations.get(0).id);
        assertEquals(1,archive.related(id,now,32).ids.size());
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.HOST,"host",now,0,50).observations.size());
        // Refresh Bob alone; Alice's old nick key expires independently.
        long future=now+31*day;
        IdentityRecognition.Sample refresh=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Bob","abcdef","host","acct",now+20*day,"live:1");
        write(refresh);
        archive.maintain(future,true);
        assertTrue(archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Alice",future,0,50).observations.isEmpty());
        assertTrue(archive.inspectMemberships(id,future,32).rows.stream().noneMatch(m->
                "NICK_IDENT".equals(m.kind)&&IdentityArchive.describeKey(m.kind,m.key).contains("alice")));
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Bob",future,0,50).observations.size());
    }

    @Test public void fourNickAccountVariantsKeepOneTechnicalMask() {
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Resilienza_out","uid711950","host","acct",now-60_000,"live:case");
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Resilienza_out","uid711950","host",null,now-30_000,"live:case");
        IdentityRecognition.Sample c=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Resilienza","uid711950","host",null,now-30_000,"live:case");
        IdentityRecognition.Sample e=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Resilienza","uid711950","host","acct",now,"live:case");
        write(a);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(b,c,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Resilienza","uid711950","host",null,now,"live:case");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,e,
                IdentityRecognition.Kind.ACCOUNT_CHANGE)),IdentityArchive.generation()));
        long id=archive.findObservationNode(e);
        assertTrue(id>0);
        assertEquals(id,archive.findObservationNode(a));
        assertEquals(id,archive.findObservationNode(c));
        assertEquals(1,archive.readMasks(id,0,50).size());
        assertEquals("Resilienza",archive.readMasks(id,0,50).get(0).nick);
        assertEquals("acct",archive.readMasks(id,0,50).get(0).account);
        assertEquals(2,archive.readSessionEvents(id,now,32).size());
        assertEquals(id,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Resilienza_out",now,0,50).observations.get(0).id);
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.HOST,"host",now,0,50).observations.size());
        // A late sample cannot replace the newer mask or produce another one.
        write(b);
        assertEquals(1,archive.readMasks(id,0,50).size());
        assertEquals("Resilienza",archive.readMasks(id,0,50).get(0).nick);
    }

    @Test public void sameDistinctiveAnonymousMaskAcrossFourSessionsIsOneObservation() {
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Ugt","tw4nyzWpL","SimosNap-4n2nduretail.telecomitalia.it",null,now-540_000,"session:1");
        write(first);
        long id=archive.findObservationNode(first);
        assertTrue(id>0);
        for(int i=2;i<=4;i++) {
            IdentityRecognition.Sample next=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    first.nick,first.ident,first.host,i==3?"*":null,now-180_000*(4-i),"session:"+i);
            write(next);
            assertEquals(id,archive.findObservationNode(next));
        }
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Ugt",now,0,50).observations.size());
        assertEquals(1,archive.related(id,now,32).ids.size());
        assertEquals(1,archive.readMasks(id,0,50).size());
        assertEquals(now-540_000,archive.readIdentity(id).firstSeen);
        assertEquals(now,archive.readIdentity(id).lastSeen);
        IdentityRecognition.Sample otherNetwork=new IdentityRecognition.Sample("two",IRCCaseMapping.RFC1459,
                first.nick,first.ident,first.host,null,now,"session:other");
        write(otherNetwork);
        assertNotEquals(id,archive.findObservationNode(otherNetwork));
    }

    @Test public void distinctAuthenticatedAccountsDoNotShareAnonymousReconnect() {
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","acct",now-1000,"session:a");
        IdentityRecognition.Sample logout=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","*",now,"session:a");
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host",null,now,"session:b");
        write(a,logout,b);
        assertNotEquals(archive.findObservationNode(a),archive.findObservationNode(b));
        IdentityRecognition.Sample c=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","other",now,"session:c");
        write(c);
        assertNotEquals(archive.findObservationNode(a),archive.findObservationNode(c));
    }

    @Test public void upgradeCompactsIdenticalAnonymousNodesWithoutRedirects() {
        IdentityRecognition.Sample sample=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Ugt","tw4nyzWpL","host",null,now,"session:a");
        write(sample);
        long id=archive.findObservationNode(sample);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        long old= id+1;
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("INSERT INTO identities(id,network,first_seen,last_seen) VALUES(?,?,?,?)",
                    new Object[]{old,"one",now-60000,now-60000});
            db.execSQL("INSERT INTO observed_nodes SELECT ?,mapping,nick,ident,host,account,scope,? FROM observed_nodes WHERE identity_id=?",
                    new Object[]{old,now-60000,id});
            db.execSQL("INSERT INTO masks SELECT ?,nick,ident,host,account,?,? FROM masks WHERE identity_id=?",
                    new Object[]{old,now-60000,now-60000,id});
            db.execSQL("INSERT INTO identity_aliases SELECT ?,nick,?,? FROM identity_aliases WHERE identity_id=?",
                    new Object[]{old,now-60000,now-60000,id});
            db.execSQL("INSERT INTO recognition_keys(identity_id,kind,p1,p2,p3,blocked,first_seen,last_seen)"
                    + " SELECT ?,kind,p1,p2,p3,0,?,? FROM recognition_keys WHERE identity_id=?",
                    new Object[]{old,now-60000,now-60000,id});
            db.setVersion(9);
        }
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Ugt",now,0,50).observations.size());
        assertEquals(now-60000,archive.readIdentity(id).firstSeen);
        assertEquals(now-60000,archive.readMasks(id,0,50).get(0).firstSeen);
        assertNull(archive.readIdentity(old));
        assertEquals(1,archive.related(id,now,32).ids.size());
    }

    @Test public void accountlessNewSessionDoesNotReusePreviousAuthenticatedSegment() {
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","guest","host","acct",now,"session:a");
        IdentityRecognition.Sample out=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","guest","host","*",now,"session:a");
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","guest","host","*",now,"session:b");
        write(a,out,b);
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b);
        assertTrue(ai>0&&bi>0);assertNotEquals(ai,bi);
        assertEquals(ai,archive.findObservationNode(out));
        assertEquals(1,archive.related(bi,now,32).ids.size());
        IdentityRecognition.Sample different=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","guest","host","other",now,"session:c");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(out,different,
                IdentityRecognition.Kind.ACCOUNT_CHANGE)),IdentityArchive.generation()));
        assertNotEquals(ai,archive.findObservationNode(different));
        assertEquals(2,archive.related(ai,now,32).ids.size());
    }

    @Test public void sharedDatesOnlyRefreshTheActuallyObservedTuple() {
        long earlier=now-20L*86400000L, future=now+11L*86400000L;
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","account1",earlier);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host2","account2",now);
        write(a,b);
        long ai=archive.findObservationNode(a);
        long bi=archive.findObservationNode(b);
        IdentityRecognition.Sample refreshed=s("one","Alice","abcdef","host2","account2",future);
        write(refreshed);
        assertEquals(bi,archive.findObservationNode(refreshed));
        archive.maintain(future,true);
        assertNull(archive.readIdentity(ai)); // expired node is no longer retained
        assertEquals(1,archive.related(bi,future,512).ids.size());
        IdentityRecognition.Sample query=s("one","Alice","abcdef","host1","account1",future);
        IdentityArchive.Candidates candidates=archive.findCandidates(query,512);
        assertFalse(candidates.ids.contains(ai));
        assertNotNull(candidates.accountAnchor);
        assertEquals(earlier,candidates.accountAnchor.lastSeen);
    }

    @Test public void compactKeysRetainExactPackingIncludingSupplementaryCharacters() {
        String[] parts={"RFC1459","Nick\uD83D\uDE00:[]","3:abc"};
        assertArrayEquals(parts,IdentityRecognition.unpack(IdentityRecognition.pack(parts),parts.length));
        IdentityRecognition.Sample a=s("one","Nick\uD83D\uDE00[","abcdef","host1","account",now);
        IdentityRecognition.Sample b=s("one","Nick\uD83D\uDE00{","abcdef","host2","other",now);
        write(a,b);
        long ai=archive.findObservationNode(a);
        assertEquals(2,archive.related(ai,now,512).ids.size());
        String key=IdentityRecognition.keys(a).stream()
                .filter(k->k.kind==IdentityRecognition.Kind.NICK_IDENT).findFirst().get().value;
        assertTrue(archive.related(ai,now,512).evidence.stream()
                .anyMatch(e->e.kind.equals("NICK_IDENT")&&e.key.equals(key)));
    }

    @Test public void stableAccountAnchorAcrossChangingMasksAndSixtyDays() {
        long day=86400000L;
        long first=now;
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host0","AcCt",first);
        write(a);
        long oldNode=archive.findObservationNode(a);
        IdentityArchive.AccountAnchor anchor=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct");
        assertNotNull(anchor);
        for(int d=1;d<=60;d++) {
            // Different nickname, ident and host every day; identical account.
            long at=first+d*day;
            write(s("one","Nick"+d,"ident"+d,"host"+d,"ACCT",at));
            archive.maintain(at,true);
        }
        long end=first+60*day;
        archive.close();
        IdentityArchive.AccountAnchor after=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct");
        assertEquals(anchor.id,after.id);
        assertEquals(first,after.firstSeen);
        assertEquals(end,after.lastSeen);
        assertEquals(after.id,archive.readAccountAnchor(after.id).id);
        assertNull(archive.readIdentity(oldNode));
        IdentityRecognition.Sample query=s("one","NewNick","newident","newhost","acct",end);
        IdentityArchive.Candidates candidates=archive.findCandidates(query,512);
        assertEquals(31,candidates.ids.size()); // inclusive cutoff
        assertEquals(anchor.id,candidates.accountAnchor.id);
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
            for(String table:new String[]{"identities","masks","observed_nodes","accounts","recognition_dates"}) {
                try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM "+table,null)) {
                    assertTrue(c.moveToFirst());
                    assertEquals(table,31,c.getInt(0));
                }
            }
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM account_anchors",null)) {
                assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));
            }
            try(android.database.Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)) {
                assertFalse(c.moveToFirst());
            }
        }
        archive.maintain(end+31*day,true);
        IdentityRecognition.Sample later=s("one","Later","another","newhost","acct",end+31*day);
        IdentityArchive.Candidates expired=archive.findCandidates(later,512);
        assertTrue(expired.ids.isEmpty());
        assertEquals(anchor.id,expired.accountAnchor.id);
        write(later);
        assertEquals(anchor.id,archive.findCandidates(later,512).accountAnchor.id);
        assertTrue(archive.clear());
        assertNull(archive.readAccountAnchor(anchor.id));
    }

    @Test public void permanentAccountScopeAndSuppressionRemainSeparate() {
        IdentityRecognition.Sample a=s("one","Alice","guest","host1","A[cct",now);
        IdentityRecognition.Sample b=s("one","Bob","guest","host2","a{cct",now);
        IdentityRecognition.Sample other=s("two","Alice","guest","host1","A[cct",now);
        IdentityRecognition.Sample ascii=new IdentityRecognition.Sample("one",IRCCaseMapping.ASCII,
                "Alice","guest","host1","A[cct",now);
        write(a,b,other,ascii);
        IdentityArchive.AccountAnchor anchor=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"A[cct");
        assertNotNull(anchor);
        assertEquals(anchor.id,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"a{cct").id);
        assertNotEquals(anchor.id,archive.findAccountAnchor("two",IRCCaseMapping.RFC1459,"A[cct").id);
        assertNotEquals(anchor.id,archive.findAccountAnchor("one",IRCCaseMapping.ASCII,"A[cct").id);
        assertNull(archive.findAccountAnchor("one",IRCCaseMapping.ASCII,"a{cct"));
        assertNull(archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"*"));
        assertNull(archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"0"));
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b);
        String key=IdentityRecognition.keys(a).get(0).value;
        archive.suppressKey(ai,"ACCOUNT",key,true);
        write(a);
        assertEquals(Collections.singletonList(ai),archive.related(ai,now,512).ids);
        IdentityArchive.Candidates direct=archive.findCandidates(a,512);
        assertEquals(Collections.singletonList(bi),direct.ids);
        assertEquals(anchor.id,direct.accountAnchor.id);
    }

    @Test public void upgradeFromV4AggregatesAccountsWithoutChangingActiveGraph() {
        long first=now-20L*86400000L, future=now+11L*86400000L;
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host1","Account",first);
        IdentityRecognition.Sample b=s("one","Bob","otherid","host2","account",now);
        IdentityRecognition.Sample c=s("two","Bob","otherid","host2","account",now);
        write(a,b,c);
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b);
        String key=IdentityRecognition.keys(a).get(0).value;
        archive.suppressKey(ai,"ACCOUNT",key,true);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE private_query_accounts");
            db.execSQL("DROP TABLE account_anchors");
            db.setVersion(4);
        }
        IdentityArchive.AccountAnchor anchor=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"ACCOUNT");
        assertNotNull(anchor);
        assertEquals(first,anchor.firstSeen);
        assertEquals(now,anchor.lastSeen);
        assertEquals(ai,archive.findObservationNode(a));
        assertEquals(bi,archive.findObservationNode(b));
        assertEquals(Collections.singletonList(ai),archive.related(ai,now,512).ids);
        archive.maintain(future,true);
        assertNull(archive.readIdentity(ai));
        assertNotNull(archive.readIdentity(bi));
        assertEquals(anchor.id,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"account").id);
    }

    @Test public void legacyExactAccountAnchorSurvivesAllRawNodes() {
        long old=now-20L*86400000L;
        long a=archive.createIdentity("one",old),b=archive.createIdentity("one",now);
        assertTrue(archive.recordBatch(Arrays.asList(
                new IdentityArchive.Observation(a,"Alice","abcdef","host1","Exact",old),
                new IdentityArchive.Observation(b,"Bob","otherid","host2","Exact",now))));
        IdentityArchive.AccountAnchor anchor=archive.findAccountAnchor("one",null,"Exact");
        assertNotNull(anchor);assertEquals(old,anchor.firstSeen);
        assertNull(archive.findAccountAnchor("one",null,"exact"));
        archive.maintain(now+31L*86400000L,true);
        assertNull(archive.readIdentity(a));assertNull(archive.readIdentity(b));
        assertEquals(anchor.id,archive.findAccountAnchor("one",null,"Exact").id);
    }

}
