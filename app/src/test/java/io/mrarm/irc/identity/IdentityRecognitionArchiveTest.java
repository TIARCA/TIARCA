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
        IdentityArchiveSettings.setExpiryDays(context,30);
        now=System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION)
                .remove(IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }
    private IdentityRecognition.Sample s(String network,String nick,String ident,String host,String account,long at) {
        return new IdentityRecognition.Sample(network,IRCCaseMapping.RFC1459,nick,ident,host,account,at);
    }
    private void write(IdentityRecognition.Sample... samples) {
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        for(IdentityRecognition.Sample sample:samples)events.add(new IdentityRecognition.Event(sample));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
    }
    private void markInventoryReady() {
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
    }

    @Test public void describeEveryLongCloakKeyWithoutUsingOldArity() {
        IdentityRecognition.Sample sample=s(IdentityRecognition.SIMOSNAP,"Clarice","abcdef",
                "SimosNap-a.b.c.d.e.IP",null,now);
        for(IdentityRecognition.Key key:IdentityRecognition.keys(sample)){
            String description=IdentityArchive.describeKey(key.kind.name(),key.value());
            if(key.kind.name().endsWith("IP1"))assertTrue(description.endsWith("d.e.IP"));
            if(key.kind.name().endsWith("IP2"))assertTrue(description.endsWith("c.d.e.IP"));
        }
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
    @Test public void explicitNickChangeKeepsOneTechnicalIdEvenWithoutMatchingKeys() {
        IdentityRecognition.Sample a=s("one","Guest1","guest","localhost",null,now);
        IdentityRecognition.Sample b=s("one","Guest2","guest","localhost",null,now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(a,b,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        long id=archive.findObservationNode(a);
        assertTrue(id>0);assertEquals(id,archive.findObservationNode(b));
        assertEquals(1,archive.related(id,now,32).ids.size());
        assertEquals(1,archive.readMasks(id,0,50).size());
        assertTrue(archive.findCandidates(a,32).ids.isEmpty());
    }
    @Test public void committedMaskCacheCannotSurviveRetentionOrCrossNetworks(){
        IdentityRecognition.Sample old=s("one","Alice","abcdef","host1","account1",now-31L*86400000L);
        write(old);
        assertTrue(archive.findObservationNode(old)>0);
        markInventoryReady(); archive.maintain(now,true,false);
        assertEquals(0,archive.findObservationNode(old));
        IdentityRecognition.Sample other=s("two","Alice","abcdef","host1","account1",now);
        IdentityRecognition.Sample fresh=s("one","Alice","abcdef","host1","account2",now);
        write(other,fresh);
        long a=archive.findObservationNode(other),b=archive.findObservationNode(fresh);
        assertTrue(a>0&&b>0);assertNotEquals(a,b);
        assertEquals(0,archive.findObservationNode(old));
    }
    @Test public void technicalExpiryDoesNotRefreshUnobservedKeysAndExpiresUnpinnedAccounts() {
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
        markInventoryReady(); archive.maintain(future,true);
        assertEquals(1,archive.related(archive.findObservationNode(b),future,32).ids.size());
        assertNull(archive.readIdentity(oldNode));
        assertNull(archive.findCandidates(query,32).accountAnchor);
    }
    @Test public void maintenanceFailureIsIndependentOfCommittedRecognitionAndCanRetry() {
        IdentityRecognition.Sample recent=s("one","Recent","abcdef","recent-host","",now);
        IdentityRecognition.Sample expired=s("one","Expired","abcdef","old-host","",now-31L*86400000L);
        write(recent);
        write(expired);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TRIGGER fail_prune BEFORE DELETE ON observed_nodes "
                    +"BEGIN SELECT RAISE(ABORT,'test maintenance failure'); END");
        }
        IdentityRecognition.Sample next=s("one","Next","abcdef","next-host","",now+1);
        // A live write must succeed even while retention would fail.
        write(next);
        long nextId=archive.findObservationNode(next);
        long expiredId=archive.findObservationNode(expired);
        assertTrue(nextId>0);
        assertTrue(expiredId>0);
        try {
            markInventoryReady(); archive.maintain(now,true,false);
            fail("Injected maintenance failure must be observable");
        } catch(android.database.sqlite.SQLiteException expected) {
            assertTrue(expected.getMessage().contains("test maintenance failure"));
        }
        assertEquals(nextId,archive.findObservationNode(next));
        assertNotNull(archive.readIdentity(expiredId));
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TRIGGER fail_prune");
        }
        // Recording still does not trigger a global prune after recovery.
        write(recent);
        assertNotNull(archive.readIdentity(expiredId));
        markInventoryReady(); archive.maintain(now,true,false);
        assertEquals(0,archive.findObservationNode(expired));
        assertNull(archive.readIdentity(expiredId));
        assertEquals(nextId,archive.findObservationNode(next));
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

    @Test public void upgradeDropsSessionEventsButPreservesIdentityAndNicknames() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        IdentityRecognition.Sample b=s("one","Bob","abcdef","host","acct",now);
        write(a);
        long node=archive.findObservationNode(a);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                a,b,IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        long account=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TABLE identity_session_events(identity_id INTEGER,at INTEGER,kind TEXT,before_nick INTEGER,after_nick INTEGER,account INTEGER)");
            db.execSQL("INSERT INTO identity_session_events VALUES(?,?,?,?,?,?)",new Object[]{node,now,"NICK_CHANGE",1,1,1});
            db.setVersion(21);
        }
        assertEquals(node,archive.findObservationNode(a));
        assertEquals(node,archive.findObservationNode(b));
        assertEquals(account,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id);
        assertEquals(node,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Alice",now,0,50).observations.get(0).id);
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='identity_session_events'",null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0,c.getInt(0));
        }
    }

    @Test public void fullGraphExceedsFormer512NodeCeiling() {
        IdentityRecognition.Sample[] first=new IdentityRecognition.Sample[512];
        for(int i=0;i<first.length;i++)first[i]=s("one","Nick"+i,"guest","host"+i,"sharedAccount",now);
        write(first);
        IdentityRecognition.Sample[] more=new IdentityRecognition.Sample[8];
        for(int i=0;i<more.length;i++)more[i]=s("one","More"+i,"guest","extra"+i,"sharedAccount",now);
        write(more);
        long root=archive.findObservationNode(first[0]);
        IdentityArchive.Candidates full=archive.relatedComplete(root,now);
        assertTrue(full.complete);
        assertEquals(520,full.ids.size());
        assertEquals(519,full.evidence.size());
        // Complete membership uses a batched frontier; evidence and bounded
        // projections must still return exactly the same verified component.
        assertNull(archive.moderationProjectionIds(root,now,64));
        assertEquals(new java.util.HashSet<>(full.ids),
                new java.util.HashSet<>(archive.moderationComponentIds(root,now)));
        long blocked=archive.findObservationNode(first[300]);
        archive.suppressKey(blocked,"ACCOUNT",full.evidence.get(0).key,true);
        java.util.List<Long> remaining=archive.moderationComponentIds(root,now);
        assertEquals(519,remaining.size());
        assertFalse(remaining.contains(blocked));
        assertEquals(new java.util.HashSet<>(archive.relatedComplete(root,now).ids),
                new java.util.HashSet<>(remaining));
    }

    @Test public void pinnedAliasRetentionDoesNotDiscardTheFirstOfManyRenames() {
        long at=now;
        IdentityRecognition.Sample first=s("one","Nick0","abcdef","host","acct",at);
        write(first);
        long node=archive.findObservationNode(first);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/node/"+node);
        String scope="session:1";
        for(int i=0;i<40;i++) {
            IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Nick"+i,"abcdef","host","acct",at+i,scope);
            IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Nick"+(i+1),"abcdef","host","acct",at+i,scope);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,after,
                    IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        }
        long future=now+31L*86400000L;
        markInventoryReady(); archive.maintain(future,true);
        assertEquals(node,archive.findObservationNode(s("one","Nick0","abcdef","host","acct",future)));
        assertEquals(node,archive.findObservationNode(s("one","Nick40","abcdef","host","acct",future)));
    }

    @Test public void sharedTechnicalMasksStoreOnlyActualAliasesAndKeepOwnersSeparate() {
        String[] names={"Alpha","Beta","Gamma","Delta","Epsilon","Zeta","Eta"};
        long[] ids=new long[names.length];
        for(int i=0;i<names.length;i++) {
            IdentityRecognition.Sample sample=s("one",names[i],"abcdef",i<4?"host-a":"host-b","",now+i);
            write(sample);ids[i]=archive.findObservationNode(sample);
            assertTrue(ids[i]>0);
        }
        assertEquals(7,java.util.Arrays.stream(ids).distinct().count());
        assertEquals(4,archive.relatedComplete(ids[0],now+10).ids.size());
        for(int i=0;i<100;i++)write(s("one",names[i%7],"abcdef",i%7<4?"HOST-A":"HOST-B","",now+20+i));
        write(s("one","Alpha","otherident","host-a","",now+200));
        write(s("one","Alpha","abcdef","host-a","account1",now+201));
        write(s("one","Alpha","abcdef","host-a","account2",now+202));
        write(s("two","Alpha","abcdef","host-a","",now+203));
        write(new IdentityRecognition.Sample("one",IRCCaseMapping.ASCII,"Alpha","abcdef","host-a","",now+204));
        assertEquals(0,archive.findObservationNode(s("one","Beta","abcdef","host-b","",now+205)));
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM technical_masks",null)) {
                assertTrue(c.moveToFirst());assertEquals(5,c.getInt(0));
            }
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM identity_aliases",null)) {
                assertTrue(c.moveToFirst());assertEquals(11,c.getInt(0));
            }
            try(android.database.Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)){assertFalse(c.moveToFirst());}
        }
        markInventoryReady(); archive.maintain(now+31L*86400000L,true);
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor c=db.rawQuery("SELECT count(*) FROM technical_masks",null)) {
            assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0));
        }
    }

    @Test public void upgrade17NormalizesMasksAndEventsWithoutChangingOwners() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now-1000);
        IdentityRecognition.Sample b=s("one","Bob","abcdef","HOST","acct",now-900);
        write(a);long node=archive.findObservationNode(a);
        IdentityRecognition.Sample before=s("one","Alice","abcdef","host","acct",b.at);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                before,b,IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        assertEquals(node,archive.findObservationNode(b));
        long account=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        String namespace=archive.archiveInstance();
        archive.pinPrivateOwner("server",namespace+"/node/"+node);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        // Construct the exact old v17 layouts, with actual old-format data.
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("ALTER TABLE identity_aliases RENAME TO normalized_aliases");
            db.execSQL("DROP INDEX identity_alias_expiry");
            db.execSQL("CREATE TABLE identity_aliases(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    +"nick INTEGER NOT NULL REFERENCES atoms(id),mask_key TEXT NOT NULL,account_key INTEGER NOT NULL REFERENCES atoms(id),"
                    +"first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,PRIMARY KEY(identity_id,mask_key),UNIQUE(mask_key,account_key)) WITHOUT ROWID");
            try(android.database.Cursor c=db.rawQuery("SELECT x.identity_id,x.nick,n.value,i.value,h.value,x.account_key,x.first_seen,x.last_seen"
                    +" FROM normalized_aliases x JOIN technical_masks t ON t.id=x.mask_id JOIN atoms n ON n.id=x.nick_key"
                    +" JOIN atoms i ON i.id=t.ident JOIN atoms h ON h.id=t.host",null)) {
                while(c.moveToNext())db.execSQL("INSERT INTO identity_aliases VALUES(?,?,?,?,?,?)",
                        new Object[]{c.getLong(0),c.getLong(1),IdentityRecognition.pack("one","RFC1459",c.getString(2),c.getString(3),c.getString(4)),
                                c.getLong(5),c.getLong(6),c.getLong(7)});
            }
            db.execSQL("DROP TABLE normalized_aliases");
            db.execSQL("DROP TABLE unassigned_observations");
            db.execSQL("DROP TABLE technical_masks");
            db.execSQL("CREATE INDEX identity_alias_expiry ON identity_aliases(last_seen)");
            db.execSQL("CREATE TABLE identity_session_events(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    +"at INTEGER NOT NULL,kind TEXT NOT NULL,before_nick TEXT NOT NULL,after_nick TEXT NOT NULL,account TEXT NOT NULL,"
                    +"PRIMARY KEY(identity_id,at,kind,before_nick,after_nick,account)) WITHOUT ROWID");
            db.execSQL("INSERT INTO identity_session_events VALUES(?,?,?,?,?,?)",new Object[]{node,now,"NICK_CHANGE","Alice","Bob","acct"});
            db.execSQL("CREATE INDEX identity_session_events_expiry ON identity_session_events(at)");
            db.setVersion(17);
        }
        assertEquals(namespace,archive.archiveInstance());
        assertEquals(node,archive.findObservationNode(a));
        assertEquals(node,archive.findObservationNode(b));
        assertEquals(account,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id);
        markInventoryReady(); archive.maintain(now+31L*86400000L,true);
        assertNotNull(archive.readIdentity(node));
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(IdentityArchive.SCHEMA_VERSION,db.getVersion());
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM technical_masks",null)) {
                assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));
            }
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM identity_aliases",null)) {
                assertTrue(c.moveToFirst());assertEquals(2,c.getInt(0));
            }
            try(android.database.Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)){assertFalse(c.moveToFirst());}
        }
    }

    @Test public void upgrade19NarrowsLongCloaksWithoutLosingDatesOrBlocks() {
        IdentityRecognition.Sample sample=s(IdentityRecognition.SIMOSNAP,"Alice","abcdef",
                "SimosNap-a.b.c.d.e.IP",null,now);
        write(sample);
        long node=archive.findObservationNode(sample);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            // Current IP1 has the old IP2 representation. Restore old layout.
            db.execSQL("DELETE FROM recognition_keys WHERE kind IN(6,10)");
            db.execSQL("UPDATE recognition_keys SET kind=kind+1,blocked=1 WHERE kind IN(5,9)");
            db.execSQL("INSERT OR IGNORE INTO atoms(value) VALUES(?)",
                    new Object[]{IdentityRecognition.pack("6","e")});
            db.execSQL("INSERT INTO recognition_keys SELECT identity_id,kind-1,p1,"
                    +"CASE WHEN kind=10 THEN (SELECT id FROM atoms WHERE value=?) ELSE p2 END,"
                    +"CASE WHEN kind=6 THEN (SELECT id FROM atoms WHERE value=?) ELSE p3 END,"
                    +"0,first_seen,last_seen FROM recognition_keys WHERE kind IN(6,10)",
                    new Object[]{IdentityRecognition.pack("6","e"),IdentityRecognition.pack("6","e")});
            db.setVersion(19);
        }
        assertEquals(node,archive.findObservationNode(sample));
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT k.kind,a.value,k.blocked,k.first_seen,k.last_seen"
                    +" FROM recognition_keys k JOIN atoms a ON a.id=CASE WHEN k.kind<7 THEN k.p3 ELSE k.p2 END"
                    +" WHERE k.kind IN(5,6,9,10) ORDER BY k.kind",null)) {
            assertEquals(IdentityArchive.SCHEMA_VERSION,db.getVersion());
            for(int kind:new int[]{5,9}){
                assertTrue(c.moveToNext());assertEquals(kind,c.getInt(0));
                assertEquals(IdentityRecognition.pack("6","d","e"),c.getString(1));
                assertEquals(1,c.getInt(2));assertEquals(now,c.getLong(3));assertEquals(now,c.getLong(4));
            }
            assertFalse(c.moveToNext());
        }
    }

    @Test public void upgradeDiscardsCandidateTechnicalNodesButKeepsAccounts() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        write(a);long old=archive.findObservationNode(a);
        long anchor=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        String namespace=archive.archiveInstance();
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.setVersion(10);
        }
        assertNull(archive.readIdentity(old));
        assertEquals(anchor,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id);
        assertNotEquals(namespace,archive.archiveInstance());
        write(a);assertTrue(archive.findObservationNode(a)>0);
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
        markInventoryReady(); archive.maintain(future,true);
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

    @Test public void screenshotFerdinandUnknownAndKnownAcrossUnrelatedScopesUseSameOwner() {
        long first=now-120000;
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Ferdinand25","3gLz94H6K","host",null,first,"connection:a");
        write(a);long id=archive.findObservationNode(a);
        assertTrue(id>0);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                a.nick,a.ident,a.host,"Ferdinand25",first+60000,"connection:b");
        write(b);assertEquals(id,archive.findObservationNode(b));
        write(new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                a.nick,a.ident,a.host,null,now,"connection:c"));
        assertEquals("Ferdinand25",archive.readMasks(id,0,50).get(0).account);
        assertEquals(first,archive.readIdentity(id).firstSeen);
        assertEquals(now,archive.readIdentity(id).lastSeen);
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.NICK,a.nick,now,0,50).observations.size());
        archive.close();assertEquals(id,archive.findObservationNode(b));
    }

    @Test public void distinctAccountsAndNeutralObservationShareOneLogicalIdentity() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        IdentityRecognition.Sample unknown=s("one","Alice","abcdef","host",null,now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host","other",now);
        write(a,unknown);long ai=archive.findObservationNode(a);
        assertEquals(ai,archive.findObservationNode(unknown));
        write(b,unknown);long bi=archive.findObservationNode(b);
        assertTrue(bi>0);assertNotEquals(ai,bi);
        long neutral=archive.findObservationNode(unknown);
        assertTrue(neutral>0&&neutral!=ai&&neutral!=bi);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(ai,bi,neutral)),
                new java.util.HashSet<>(archive.moderationComponentIds(neutral,now)));
        write(unknown);archive.close();
        assertEquals(neutral,archive.findObservationNode(unknown));
        assertFalse(IdentityRecognition.authenticated(archive.readMasks(neutral,0,50).get(0).account));
        assertEquals(3,archive.searchLocal("one",IdentityArchive.SearchField.NICK,"Alice",now,0,50).observations.size());
    }

    @Test public void ambiguousEvidenceSurvivesReopenWithoutCreatingAnOwner() {
        IdentityRecognition.Sample a=s("one","Alice","guest","host","acct",now-1000);
        IdentityRecognition.Sample b=s("one","Alice","guest","host","other",now-900);
        write(a,b);
        long ai=archive.findObservationNode(a),bi=archive.findObservationNode(b);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        // Exercise the non-destructive v18 upgrade.
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE unassigned_observations");
            db.setVersion(18);
        }
        IdentityRecognition.Sample unknown=s("one","Alice","guest","host",null,now);
        write(unknown,s("one","Alice","guest","host",null,now+1000),
                s("one","Alice","guest","host",null,now-500));
        assertEquals(0,archive.findObservationNode(unknown));
        assertEquals(ai,archive.findObservationNode(a));
        assertEquals(bi,archive.findObservationNode(b));
        assertEquals(a.at,archive.readIdentity(ai).lastSeen);
        assertEquals(b.at,archive.readIdentity(bi).lastSeen);
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT nick,account,first_seen,last_seen FROM unassigned_observations",null)) {
            assertTrue(c.moveToFirst());
            assertEquals("Alice",c.getString(0));assertEquals("",c.getString(1));
            assertEquals(now-500,c.getLong(2));assertEquals(now+1000,c.getLong(3));
            assertFalse(c.moveToNext());
        }
        markInventoryReady(); archive.maintain(now+31L*86400000L,true);
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT count(*) FROM unassigned_observations",null)) {
            assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0));
        }
    }

    @Test public void thousandMessagesTwentyNickChangesTenReconnectsAndLogoutsStayOneNode() {
        String nick="Nick0",scope="scope:0";
        long at=now-5000;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                nick,"abcdef","host",null,at,scope);
        write(first);long id=archive.findObservationNode(first);
        assertTrue(id>0);
        for(int batch=0;batch<10;batch++) {
            java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
            for(int i=0;i<100;i++)events.add(new IdentityRecognition.Event(new IdentityRecognition.Sample(
                    "one",IRCCaseMapping.RFC1459,nick,"abcdef","host",i%2==0?null:"acct",++at,"scope:"+batch)));
            assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        }
        for(int i=1;i<=20;i++) {
            String next="Nick"+i;
            IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    nick,"abcdef","host",null,++at,scope);
            IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    next,"abcdef","host",null,at,scope);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(a,b,
                    IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
            nick=next;
            IdentityRecognition.Sample logout=s("one",nick,"abcdef","host","*",++at);
            IdentityRecognition.Sample login=s("one",nick,"abcdef","host","acct",at);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(logout,login,
                    IdentityRecognition.Kind.ACCOUNT_CHANGE)),IdentityArchive.generation()));
        }
        assertEquals(id,archive.findObservationNode(s("one",nick,"abcdef","host","acct",now)));
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.HOST,"host",now,0,50).observations.size());
        assertEquals(1,archive.readMasks(id,0,50).size());
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            for(String table:new String[]{"identities","observed_nodes"}) {
                try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM "+table,null)) {
                    assertTrue(c.moveToFirst());assertEquals(table,1,c.getInt(0));
                }
            }
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM identity_aliases",null)) {
                assertTrue(c.moveToFirst());assertEquals(21,c.getInt(0));
            }
            try(android.database.Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)) {
                assertFalse(c.moveToFirst());
            }
        }
        write(s("one",nick,"abcdef","otherhost","acct",now));
        assertEquals(2,archive.searchLocal("one",IdentityArchive.SearchField.NICK,nick,now,0,50).observations.size());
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
        markInventoryReady(); archive.maintain(future,true);
        assertNull(archive.readIdentity(ai)); // expired node is no longer retained
        assertEquals(1,archive.related(bi,future,512).ids.size());
        IdentityRecognition.Sample query=s("one","Alice","abcdef","host1","account1",future);
        IdentityArchive.Candidates candidates=archive.findCandidates(query,512);
        assertFalse(candidates.ids.contains(ai));
        assertNull(candidates.accountAnchor);
    }

    @Test public void batchedKeyWritesPreserveDatesBlocksAndExactAccountOwnership() {
        String network=IdentityRecognition.SIMOSNAP, host="SimosNap-a.b.c.IP";
        IdentityRecognition.Sample anonymous=s(network,"Alice","abcdef",host,"*",now);
        IdentityRecognition.Sample known=s(network,"Alice","abcdef",host,"acct",now+1000);
        write(anonymous);
        long node=archive.findObservationNode(anonymous);
        assertTrue(node>0);
        IdentityRecognition.Key blocked=IdentityRecognition.keys(anonymous).stream()
                .filter(k->k.kind==IdentityRecognition.Kind.NICK_IP1).findFirst().get();
        archive.suppressKey(node,blocked.kind.name(),blocked.value(),true);
        write(known);
        assertEquals(node,archive.findObservationNode(known));
        IdentityArchive.AccountAnchor anchor=archive.privateAccountAnchor(node,known);
        assertNotNull(anchor);
        assertEquals("acct",anchor.account);
        assertEquals(7,archive.inspectMemberships(node,now+1000,32).rows.size());
        for(IdentityArchive.Membership row:archive.inspectMemberships(node,now+1000,32).rows) {
            assertEquals(now+1000,row.lastSeen);
            assertEquals(row.kind.equals(blocked.kind.name()),row.blocked);
        }
        // An older anonymous observation only extends the observed keys'
        // first_seen. It cannot change the current account or clear a block.
        write(s(network,"Alice","abcdef",host,"*",now-1000));
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT kind,first_seen,last_seen,blocked FROM recognition_keys WHERE identity_id=?",
                    new String[]{Long.toString(node)})) {
            int count=0;
            while(c.moveToNext()) {
                int kind=c.getInt(0);
                assertEquals(kind==1?now+1000:now-1000,c.getLong(1));
                assertEquals(now+1000,c.getLong(2));
                assertEquals(kind==5?1:0,c.getInt(3));
                count++;
            }
            assertEquals(7,count);
        }
        IdentityRecognition.Key account=IdentityRecognition.keys(known).stream()
                .filter(k->k.kind==IdentityRecognition.Kind.ACCOUNT).findFirst().get();
        archive.suppressKey(node,account.kind.name(),account.value(),true);
        assertNull(archive.privateAccountAnchor(node,known));
        assertEquals(anchor.id,archive.findAccountAnchor(network,known.mapping,"acct").id);
        archive.suppressKey(node,account.kind.name(),account.value(),false);
        assertEquals(anchor.id,archive.privateAccountAnchor(node,known).id);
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
                .filter(k->k.kind==IdentityRecognition.Kind.NICK_IDENT).findFirst().get().value();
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
            markInventoryReady(); archive.maintain(at,true);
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
            for(String table:new String[]{"identities","observed_nodes"}) {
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
        markInventoryReady(); archive.maintain(end+31*day,true);
        IdentityRecognition.Sample later=s("one","Later","another","newhost","acct",end+31*day);
        IdentityArchive.Candidates expired=archive.findCandidates(later,512);
        assertTrue(expired.ids.isEmpty());
        assertNull(expired.accountAnchor);
        write(later);
        assertNotEquals(anchor.id,archive.findCandidates(later,512).accountAnchor.id);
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
        String key=IdentityRecognition.keys(a).get(0).value();
        archive.suppressKey(ai,"ACCOUNT",key,true);
        write(a);
        assertEquals(Collections.singletonList(ai),archive.related(ai,now,512).ids);
        IdentityArchive.Candidates direct=archive.findCandidates(a,512);
        assertEquals(Collections.singletonList(bi),direct.ids);
        assertEquals(anchor.id,direct.accountAnchor.id);
    }




    @Test public void onlyAccountsWithActualPrivateOwnersSurviveExpiry() {
        long day=86400000L;
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        IdentityRecognition.Sample b=s("one","Bob","abcdef2","otherhost","unused",now);
        IdentityRecognition.Sample c=s("one","Carol","abcdef3","thirdhost","nodeacct",now);
        write(a,b,c);
        long account=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        long unused=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"unused").id;
        long nodeAccount=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"nodeacct").id;
        String ns=archive.archiveInstance(),owner=ns+"/account/"+account;
        archive.pinPrivateOwner("server1",owner);
        archive.pinPrivateOwner("server2",owner);
        archive.pinPrivateOwner("server1",ns+"/node/"+archive.findObservationNode(c));
        markInventoryReady(); archive.maintain(now+30*day,true);
        assertNotNull(archive.readAccountAnchor(unused));
        markInventoryReady(); archive.maintain(now+31*day,true);
        assertNull(archive.readAccountAnchor(unused));
        assertEquals(account,archive.readAccountAnchor(account).id);
        assertNotNull(archive.readAccountAnchor(nodeAccount));
        archive.close();
        archive.reconcilePrivateOwners("server1",Collections.emptySet());
        markInventoryReady(); archive.maintain(now+31*day,true);
        assertNotNull(archive.readAccountAnchor(account));
        assertNull(archive.readAccountAnchor(nodeAccount));
        archive.reconcilePrivateOwners("server2",Collections.emptySet());
        markInventoryReady(); archive.maintain(now+31*day,true);
        assertNull(archive.readAccountAnchor(account));
    }

    @Test public void existingAccountIdsCannotExpireBeforeInventoryCompletes() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        IdentityRecognition.Sample b=s("one","Bob","abcdef2","other","unused",now);
        write(a,b);
        long account=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        long unused=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"unused").id;
        String ns=archive.archiveInstance();
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE private_account_pins");
            db.setVersion(15);
        }
        assertTrue(archive.needsAccountPinInventory());
        markInventoryReady(); archive.maintain(now+31L*86400000L,true);
        assertNotNull(archive.readAccountAnchor(account));
        assertNotNull(archive.readAccountAnchor(unused));
        archive.reconcilePrivateOwners("server",Collections.singleton(ns+"/account/"+account));
        archive.finishAccountPinInventory(ns);
        assertFalse(archive.needsAccountPinInventory());
        markInventoryReady(); archive.maintain(now+31L*86400000L,true);
        assertNotNull(archive.readAccountAnchor(account));
        assertNull(archive.readAccountAnchor(unused));
    }

    @Test public void upgradeRemovesDuplicateTablesWithoutChangingOwnerNamespace() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host","acct",now);
        write(a);
        long node=archive.findObservationNode(a);
        long account=archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id;
        String namespace=archive.archiveInstance();
        archive.pinPrivateOwner("server",namespace+"/node/"+node);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TABLE masks(dummy TEXT)");
            db.execSQL("CREATE TABLE accounts(dummy TEXT)");
            db.execSQL("CREATE TABLE private_query_accounts(dummy TEXT)");
            // Simulate the old anchor schema, which accepted mapping=0.
            db.execSQL("PRAGMA ignore_check_constraints=ON");
            db.execSQL("INSERT INTO account_anchors(network,mapping,account,first_seen,last_seen)"
                    + " SELECT network,0,account,first_seen,last_seen FROM account_anchors WHERE id=?",new Object[]{account});
            db.execSQL("PRAGMA ignore_check_constraints=OFF");
            db.setVersion(13);
        }
        assertEquals(namespace,archive.archiveInstance());
        assertEquals(node,archive.findObservationNode(a));
        assertEquals(account,archive.findAccountAnchor("one",IRCCaseMapping.RFC1459,"acct").id);
        assertEquals(1,archive.searchLocal("one",IdentityArchive.SearchField.ACCOUNT,"acct",now,0,50).accounts.size());
        assertEquals("Alice",archive.readIdentity(node).masks.get(0).nick);
        markInventoryReady(); archive.maintain(now+31L*86400000L,true);
        assertNotNull(archive.readIdentity(node));
        archive.close();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor c=db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name IN ('masks','accounts','private_query_accounts')",null)) {
            assertTrue(c.moveToFirst());
            assertEquals(0,c.getInt(0));
        }
    }
}
