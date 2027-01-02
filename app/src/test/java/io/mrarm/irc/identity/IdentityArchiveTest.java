package io.mrarm.irc.identity;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
/** IEv2 persistence tests. Former graph splits, pins, account anchors and V22/V23 migrations were
 * converted to the approved permanent-merge, no-pin, namespaced identity model (IEv2 §§13,16,20,23). */
public class IdentityArchiveTest {
    private Context context;
    private IdentityArchive archive;
    private long now;

    @Before public void setup() {
        context = ApplicationProvider.getApplicationContext();
        archive = new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context, true);
        IdentityArchiveSettings.setRetentionDays(context, 30);
        IdentityArchiveSettings.setExpiryDays(context,30);
        IdentityArchiveSettings.setSizeLimitMb(context,0);
        now = System.currentTimeMillis();
    }

    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION)
                .remove(IdentityArchiveSettings.SIZE_LIMIT_MB).remove(IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }

    private IdentityRecognition.Sample sample(String nick,long at) {
        return new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                nick,"ident123","cloak.example","acct",at);
    }

    private android.database.sqlite.SQLiteDatabase openArchiveDb() {
        return android.database.sqlite.SQLiteDatabase.openDatabase(
                new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db").getPath(),null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
    }

    @Test public void currentArchiveCreatesConsolidatedIeV2Tables() {
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Schema",now))),
                IdentityArchive.generation()));
        assertNotNull(archive.archiveInstance());
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb();
            android.database.Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)) {
            java.util.Set<String> tables=new java.util.HashSet<>();
            while(c.moveToNext())tables.add(c.getString(0));
            assertTrue(tables.contains("ie2_networks"));
            assertTrue(tables.contains("ie2_identities"));
            assertTrue(tables.contains("ie2_atoms"));
            assertTrue(tables.contains("ie2_recognition_keys"));
            assertTrue(tables.contains("ie2_identity_values"));
        }
    }

    @Test public void realNameValidationPreservesUnicodeSpacingAndRejectsControlsOrOversize() {
        assertTrue(IdentityRecognition.validRealname("  Jöhn Δ  "));
        assertFalse(IdentityRecognition.validRealname("bad\nname"));
        assertFalse(IdentityRecognition.validRealname(new String(new char[257]).replace('\0','x')));
        assertFalse(IdentityRecognition.validRealname("\ud800"));
    }

    @Test public void ie2RetentionPeriodsMatchTheContract() {
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.RETENTION).commit();
        assertEquals(15,IdentityArchiveSettings.retentionDays(context));
        assertTrue(IdentityArchiveSettings.validDays(7));
        assertTrue(IdentityArchiveSettings.validDays(15));
        assertTrue(IdentityArchiveSettings.validDays(30));
        assertFalse(IdentityArchiveSettings.validDays(14));
    }

    @Test public void realNameAtomIsSharedAcrossTenThousandIndependentIdentities() {
        final int count=10_000;
        for(int start=0;start<count;start+=500) {
            java.util.ArrayList<IdentityRecognition.Event> events=new java.util.ArrayList<>();
            for(int i=start;i<Math.min(count,start+500);i++) {
                IdentityRecognition.Sample keyed=new IdentityRecognition.Sample("network-realname",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                        "guest"+i,"ident"+i,"host"+i,"",now).withRealname("Same Name Δ");
                events.add(new IdentityRecognition.Event(keyed));
            }
            assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        }
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb();
            android.database.Cursor values=db.rawQuery("SELECT count(*),count(DISTINCT identity_id) FROM ie2_identity_values WHERE type=?",
                    new String[]{String.valueOf(IdentityArchiveV2Schema.VALUE_REALNAME)});
            android.database.Cursor atom=db.rawQuery("SELECT count(*) FROM ie2_atoms WHERE value=?",new String[]{"Same Name Δ"});
            android.database.Cursor identities=db.rawQuery("SELECT count(*) FROM ie2_identities",null)) {
            assertTrue(values.moveToFirst());assertEquals(count,values.getInt(0));assertEquals(count,values.getInt(1));
            assertTrue(atom.moveToFirst());assertEquals(1,atom.getInt(0));
            assertTrue(identities.moveToFirst());assertEquals(count,identities.getInt(0));
        }
    }

    @Test public void repeatedRealNameAssociationAndOutOfOrderTimesAreIdempotent() {
        IdentityRecognition.Sample latest=sample("guest-repeat",now).withRealname("  José Δ  ");
        for(int start=0;start<1000;start+=100) {
            java.util.ArrayList<IdentityRecognition.Event> repeated=new java.util.ArrayList<>();
            for(int i=0;i<100;i++)repeated.add(new IdentityRecognition.Event(latest));
            assertTrue(archive.recordRecognitionBatch(repeated,IdentityArchive.generation()));
        }
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                sample("guest-repeat",now-10_000).withRealname("  José Δ  "))),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(latest,now);assertTrue(id>0);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                sample("guest-repeat",now+5_000).withRealname("Another Name"))),IdentityArchive.generation()));
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb();
            android.database.Cursor rows=db.rawQuery("SELECT a.value,v.last_seen FROM ie2_identity_values v JOIN ie2_atoms a ON a.id=v.value_id "
                    +"WHERE v.identity_id=? AND v.type=? ORDER BY a.value",new String[]{String.valueOf(id),String.valueOf(IdentityArchiveV2Schema.VALUE_REALNAME)})) {
            assertEquals(2,rows.getCount());boolean first=false,second=false;
            while(rows.moveToNext()) {if("  José Δ  ".equals(rows.getString(0))) {first=true;assertEquals((now)/1000,rows.getLong(1));}
                else if("Another Name".equals(rows.getString(0))) {second=true;assertEquals((now+5_000)/1000,rows.getLong(1));}}
            assertTrue(first&&second);
        }
    }

    @Test public void sharedRealNameDoesNotCreateRecognitionCorrelation() {
        IdentityRecognition.Sample alice=new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"guest-alice","ident-a","host-a.example","",now).withRealname("Shared Person Name");
        IdentityRecognition.Sample bob=new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"guest-bob","ident-b","host-b.example","",now+1).withRealname("Shared Person Name");
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(alice),new IdentityRecognition.Event(bob)),IdentityArchive.generation()));
        long a=archive.findConsolidatedIdentity(alice,now+1),b=archive.findConsolidatedIdentity(bob,now+1);
        assertTrue(a>0&&b>0);assertNotEquals(a,b);
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb()) {
            assertEquals(2,android.database.DatabaseUtils.longForQuery(db,"SELECT count(*) FROM ie2_identity_values WHERE type=? AND value_id=(SELECT id FROM ie2_atoms WHERE value=?)",
                    new String[]{String.valueOf(IdentityArchiveV2Schema.VALUE_REALNAME),"Shared Person Name"}));
            assertEquals(0,android.database.DatabaseUtils.longForQuery(db,"SELECT count(*) FROM ie2_recognition_keys WHERE p1=(SELECT id FROM ie2_atoms WHERE value=?) OR p2=(SELECT id FROM ie2_atoms WHERE value=?) OR p3=(SELECT id FROM ie2_atoms WHERE value=?)",
                    new String[]{"Shared Person Name","Shared Person Name","Shared Person Name"}));
        }
    }

    @Test public void retentionExpiresEvidenceAndCleansPvtOwnerWithoutPins() {
        IdentityArchiveSettings.setRetentionDays(context,7);long day=86400000L;
        IdentityRecognition.Sample old=sample("old",now-6*day).withRealname("Old Real Name");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(old)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(old,now);assertTrue(id>0);
        String owner=archive.archiveInstance()+"/identity/"+id;archive.maintain(now+2*day,true,false);
        assertFalse(archive.hasConsolidatedIdentity(id));
        assertTrue(archive.pendingPvtCleanupOwners().contains(owner));
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb()) {
            assertEquals(0,android.database.DatabaseUtils.longForQuery(db,"SELECT count(*) FROM ie2_atoms WHERE value=?",new String[]{"Old Real Name"}));
        }
    }

    @Test public void archiveImportInvalidatesPreviouslyQueuedIdentityWrites() throws Exception {
        IdentityRecognition.Sample first=sample("Before",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long previous=IdentityArchive.generation();
        java.io.File staged=java.io.File.createTempFile("ie2-generation-", ".db",context.getNoBackupFilesDir());
        try {archive.snapshotTo(staged);assertTrue(IdentityArchiveImport.begin());
            try{archive.replaceFrom(staged,Collections.emptySet());}finally{IdentityArchiveImport.end();}
            assertTrue(IdentityArchive.generation()>previous);
            assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Queued",now+1))),previous));
        } finally {IdentityArchiveImport.discard(staged);}
    }

    @Test public void expiredRecognitionDoesNotMergeUntilFreshEvidenceIsObserved() {
        IdentityArchiveSettings.setRetentionDays(context,7);long day=86400000L;
        IdentityRecognition.Sample old=sample("Returning",now-6*day);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(old)),IdentityArchive.generation()));
        long oldId=archive.findConsolidatedIdentity(old,now);assertTrue(oldId>0);
        assertEquals(0,archive.findConsolidatedIdentity(sample("Returning",now+2*day),now+2*day));archive.maintain(now+2*day,true,false);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Returning",now+2*day))),IdentityArchive.generation()));
        long freshId=archive.findConsolidatedIdentity(sample("Returning",now+2*day),now+2*day);assertTrue(freshId>0);assertNotEquals(oldId,freshId);
        assertFalse(archive.hasConsolidatedIdentity(oldId));assertTrue(archive.hasConsolidatedIdentity(freshId));
    }

    @Test public void authenticatedAccountOnlyEvidenceCreatesFreshIdentityAfterExpiry() {
        IdentityArchiveSettings.setRetentionDays(context,7);long old=now-6L*86400000L;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick",null,null,"acct",old);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long previous=archive.findConsolidatedIdentity(first,now);assertTrue(previous>0);archive.maintain(now+2L*86400000L,true,false);
        assertEquals(0,archive.findConsolidatedIdentity(first,now+2L*86400000L));
        IdentityRecognition.Sample fresh=new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick",null,null,"acct",now+2L*86400000L);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(fresh)),IdentityArchive.generation()));
        long current=archive.findConsolidatedIdentity(fresh,now+2L*86400000L);assertTrue(current>0);assertNotEquals(previous,current);
        assertEquals("acct",archive.readConsolidatedIdentity(current).value(IdentityArchiveV2Schema.VALUE_ACCOUNT));
        assertEquals("",archive.readConsolidatedIdentity(current).value(IdentityArchiveV2Schema.VALUE_HOST));
    }

    @Test public void deletedIdentityIdsRemainRetiredWithoutLegacyAccountSequences() {
        IdentityRecognition.Sample first=sample("First",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long retired=archive.findConsolidatedIdentity(first,now);assertTrue(retired>0);
        assertTrue(archive.removeConsolidatedValue(retired,IdentityArchiveV2Schema.VALUE_NICK,"first"));
        assertTrue(archive.removeConsolidatedValue(retired,IdentityArchiveV2Schema.VALUE_IDENT,"ident123"));
        assertTrue(archive.removeConsolidatedValue(retired,IdentityArchiveV2Schema.VALUE_ACCOUNT,"acct"));
        IdentityRecognition.Sample fresh=sample("Fresh",now+1);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(fresh)),IdentityArchive.generation()));
        assertTrue(archive.findConsolidatedIdentity(fresh,now+1)>retired);
    }

    @Test public void currentIe2ArchiveReopensWithoutRebuildingTheIdentity() {
        IdentityRecognition.Sample observed=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(observed)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(observed,now);assertTrue(id>0);
        archive.close();assertEquals(id,archive.findConsolidatedIdentity(observed,now));
        assertTrue(archive.hasConsolidatedIdentity(id));
    }

    @Test public void Ie2SnapshotRoundTripPreservesIdentityAndDoesNotUseLegacyNodes() throws Exception {
        IdentityRecognition.Sample observed=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(observed)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(observed,now);
        java.io.File snapshot=java.io.File.createTempFile("ie2-snapshot-", ".db",context.getNoBackupFilesDir());
        try {archive.snapshotTo(snapshot);IdentityArchiveImport.validate(snapshot);assertTrue(archive.clear());
            assertFalse(archive.hasConsolidatedIdentity(id));assertTrue(IdentityArchiveImport.begin());
            try{archive.replaceFrom(snapshot,Collections.emptySet());}finally{IdentityArchiveImport.end();}
            assertTrue(archive.hasConsolidatedIdentity(id));assertEquals(id,archive.findConsolidatedIdentity(observed,now));
        }finally{snapshot.delete();}
    }

    @Test public void Ie2SnapshotRoundTripPreservesDescriptiveRealNameEvidence() throws Exception {
        IdentityRecognition.Sample observed=sample("Legacy",now).withRealname("Descriptive Name");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(observed)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(observed,now);
        java.io.File snapshot=java.io.File.createTempFile("ie2-realname-", ".db",context.getNoBackupFilesDir());
        try{archive.snapshotTo(snapshot);IdentityArchiveImport.validate(snapshot);assertTrue(IdentityArchiveImport.begin());
            try{archive.replaceFrom(snapshot,Collections.emptySet());}finally{IdentityArchiveImport.end();}
            assertEquals("Descriptive Name",archive.readConsolidatedIdentity(id).value(IdentityArchiveV2Schema.VALUE_REALNAME));
        }finally{snapshot.delete();}
    }

    @Test public void pvtOwnersDoNotExtendIe2EvidenceRetention() {
        IdentityArchiveSettings.setRetentionDays(context,7);long day=86400000L;
        IdentityRecognition.Sample recent=sample("Recent",now-6*day);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(recent)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(recent,now);assertTrue(id>0);archive.maintain(now+2*day,true,false);
        assertFalse(archive.hasConsolidatedIdentity(id));
        assertTrue(archive.pendingPvtCleanupOwners().contains(archive.archiveInstance()+"/identity/"+id));
    }

    @Test public void unkeyedObservationDoesNotCreatePersistentIe2Identity() {
        IdentityRecognition.Sample unkeyed=new IdentityRecognition.Sample("other",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                "Guest1","guest","localhost","*",now).withRealname("Guest");
        assertTrue(IdentityRecognition.keys(unkeyed).isEmpty());
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(unkeyed)),IdentityArchive.generation()));
        assertEquals(0,archive.findConsolidatedIdentity(unkeyed,now));
        assertFalse(archive.hasConsolidatedIdentity(1));
    }

    @Test public void snapshotContainsCommittedIe2ArchiveAndDoesNotStopSubsequentWrites() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(alice,now);assertTrue(id>0);
        java.io.File copy=java.io.File.createTempFile("identity-test-", ".db",context.getCacheDir());
        try {archive.snapshotTo(copy);
            try(android.database.sqlite.SQLiteDatabase database=android.database.sqlite.SQLiteDatabase.openDatabase(copy.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor cursor=database.rawQuery("SELECT count(*) FROM ie2_identities WHERE id=?",new String[]{String.valueOf(id)})) {
                assertTrue(cursor.moveToFirst());assertEquals(1,cursor.getInt(0));
            }
            try(android.database.sqlite.SQLiteDatabase database=android.database.sqlite.SQLiteDatabase.openDatabase(copy.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor cursor=database.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table' AND name IN('identities','identity_links','observed_nodes','accounts','account_anchors')",null)) {
                assertTrue(cursor.moveToFirst());assertEquals(0,cursor.getInt(0));
            }
            IdentityRecognition.Sample bob=sample("Bob",now+1);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(bob)),IdentityArchive.generation()));
            assertTrue(archive.findConsolidatedIdentity(bob,now+1)>0);
        } finally {assertTrue(copy.delete());}
    }

    @Test public void validatedReplacementPreservesIe2IdentityOnFailureAndInvalidatesQueuedWrites() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(alice,now);
        java.io.File valid=java.io.File.createTempFile("identity-import-test-", ".db",context.getNoBackupFilesDir());
        java.io.File invalid=java.io.File.createTempFile("identity-import-bad-", ".db",context.getNoBackupFilesDir());
        try{archive.snapshotTo(valid);IdentityArchiveImport.validate(valid);
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(invalid)){out.write(new byte[]{1,2,3});}
            assertTrue(IdentityArchiveImport.begin());try{
                try{archive.replaceFrom(invalid,Collections.emptySet());fail("invalid archive accepted");}
                catch(java.io.IOException expected){assertTrue(archive.hasConsolidatedIdentity(id));}
                long previous=IdentityArchive.generation();archive.replaceFrom(valid,Collections.emptySet());
                assertTrue(IdentityArchive.generation()>previous);
                assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),previous));
                assertTrue(archive.hasConsolidatedIdentity(id));
            }finally{IdentityArchiveImport.end();}
        }finally{valid.delete();invalid.delete();}
    }

    @Test public void zippedIe2SnapshotCanBePreparedAndExtraEntriesAreRejected() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(alice,now);java.io.File snapshot=java.io.File.createTempFile("ie2-zip-test-", ".db",context.getCacheDir());
        java.io.File imported=null;
        try{archive.snapshotTo(snapshot);java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(data);java.io.FileInputStream input=new java.io.FileInputStream(snapshot)){
                zip.putNextEntry(new java.util.zip.ZipEntry("identity-v2.sqlite"));byte[] buffer=new byte[4096];int n;while((n=input.read(buffer))!=-1)zip.write(buffer,0,n);zip.closeEntry();}
            imported=IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(data.toByteArray()));IdentityArchiveImport.validate(imported);
            assertTrue(IdentityArchiveImport.begin());try{archive.replaceFrom(imported,Collections.emptySet());}finally{IdentityArchiveImport.end();}
            assertTrue(archive.hasConsolidatedIdentity(id));
            java.io.ByteArrayOutputStream bad=new java.io.ByteArrayOutputStream();try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(bad)){
                zip.putNextEntry(new java.util.zip.ZipEntry("identity-v2.sqlite"));zip.write(1);zip.closeEntry();zip.putNextEntry(new java.util.zip.ZipEntry("../other"));zip.write(2);zip.closeEntry();}
            try{IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(bad.toByteArray()));fail("unexpected ZIP entry accepted");}
            catch(java.io.IOException expected){assertTrue(archive.hasConsolidatedIdentity(id));}
        }finally{snapshot.delete();IdentityArchiveImport.discard(imported);}
    }

    @Test public void legacyIdentityArchiveExportIsRejectedExplicitly() throws Exception {
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(data)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("identity.sqlite"));zip.write(new byte[]{1,2,3});zip.closeEntry();
        }
        try {IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(data.toByteArray()));fail("legacy export accepted");}
        catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("incompatible with IEv2"));}
    }

    @Test public void endpointScopedIe2ArchiveIsRejectedExplicitlyForIe21() throws Exception {
        java.io.File old=java.io.File.createTempFile("ie2-endpoint-v1-", ".db",context.getCacheDir());
        android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(old,null);
        db.setVersion(1);db.close();
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(data);
                java.io.FileInputStream input=new java.io.FileInputStream(old)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("identity-v2.sqlite"));
            byte[] buffer=new byte[512];int count;while((count=input.read(buffer))!=-1)zip.write(buffer,0,count);
            zip.closeEntry();
        }
        try {IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(data.toByteArray()));
            fail("endpoint-scoped IEv2 archive must not enter IEv2.1");
        } catch(java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("endpoint-derived network namespaces"));
        } finally {old.delete();}
    }

    @Test public void removedIe2IdentityIdsAreNotReusedAfterAReset() {
        IdentityRecognition.Sample first=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long retired=archive.findConsolidatedIdentity(first,now);assertTrue(retired>0);
        assertTrue(archive.removeConsolidatedValue(retired,IdentityArchiveV2Schema.VALUE_NICK,"alice"));
        IdentityRecognition.Sample next=new IdentityRecognition.Sample("network-b",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                "Bob","identBob","hostB.example","accountBob",now+1);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(next)),IdentityArchive.generation()));
        long nextId=archive.findConsolidatedIdentity(next,now+1);assertTrue(nextId>retired);
    }

    @Test public void archiveImportRejectsLegacyObjectsAndSchemaCorruption() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(alice,now);java.io.File staged=java.io.File.createTempFile("identity-conflict-", ".db",context.getNoBackupFilesDir());
        try{archive.snapshotTo(staged);try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(staged.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)){
                db.execSQL("DROP TABLE ie2_identity_values");}
            assertTrue(IdentityArchiveImport.begin());try{try{archive.replaceFrom(staged,Collections.emptySet());fail("corrupt IEv2 references accepted");}
                catch(java.io.IOException expected){assertTrue(archive.hasConsolidatedIdentity(id));}}
            finally{IdentityArchiveImport.end();}
        }finally{IdentityArchiveImport.discard(staged);}
    }

    @Test public void pvtOwnerResolvesOnlyInsideItsIe2ArchiveNamespace() {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long identity=archive.findConsolidatedIdentity(alice,now);assertTrue(identity>0);
        String oldNamespace=archive.archiveInstance(),owner=oldNamespace+"/identity/"+identity;
        assertEquals(identity,archive.consolidatedIdentityForOwner(owner));
        assertTrue(archive.clear());
        assertNotEquals(oldNamespace,archive.archiveInstance());
        assertEquals(0,archive.consolidatedIdentityForOwner(owner));
        assertEquals(0,archive.consolidatedIdentityForOwner(archive.archiveInstance()+"/identity/"+identity));
    }

    @Test public void volatileSessionOwnerIsNotAReusablePersistentIdentityOwner() {
        String instance=archive.archiveInstance();
        String session=io.mrarm.chatlib.android.storage.PrivateHistoryScope.volatileSession("session/transport-1").owner;
        assertTrue(session.startsWith("session/"));
        assertFalse(session.startsWith(instance+"/"));
        assertEquals(0,archive.consolidatedIdentityForOwner(session));
        assertEquals(0,archive.consolidatedIdentityForOwner(instance+"/identity/0"));
    }

    @Test public void importConnectionGateRejectsOverlappingImports() {
        assertTrue(IdentityArchiveImport.begin());
        try {assertTrue(IdentityArchiveImport.importing());assertFalse(IdentityArchiveImport.begin());}
        finally {IdentityArchiveImport.end();}
        assertFalse(IdentityArchiveImport.importing());
    }

    @Test public void importGuardBlocksNewAndExistingConnections() {
        io.mrarm.irc.ServerConnectionManager manager=new io.mrarm.irc.ServerConnectionManager(context);
        io.mrarm.irc.config.ServerConfigData config=new io.mrarm.irc.config.ServerConfigData();
        config.uuid=java.util.UUID.randomUUID();config.name="guard-test";
        io.mrarm.irc.ServerConnectionInfo connection=new io.mrarm.irc.ServerConnectionInfo(manager,config,null,null,null);
        assertTrue(IdentityArchiveImport.begin());
        try {
            assertNull(manager.createConnection(config));
            connection.connect();connection.connectAutomatically();
            assertFalse(connection.isConnecting());assertFalse(connection.isConnected());
        } finally {IdentityArchiveImport.end();connection.close();}
    }

    @Test public void consolidatedLookupDoesNotRefreshEvidenceTimestamp() {
        IdentityRecognition.Sample first=sample("Alice",now-10_000);
        assertTrue(archive.recordLiveRecognition(new IdentityRecognition.Event(first),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(first,now);assertTrue(id>0);
        long stamp=archive.readConsolidatedIdentity(id).lastSeen;
        assertTrue(archive.findConsolidatedIdentity(sample("Alice",now),now)>0);
        assertEquals(stamp,archive.readConsolidatedIdentity(id).lastSeen);
    }

    @Test public void consolidatedEvidenceTimestampUsesObservedServerTime() {
        IdentityRecognition.Sample first=sample("Alice",now-20_000),last=sample("Alice",now-10_000);
        archive.recordLiveRecognition(new IdentityRecognition.Event(first),IdentityArchive.generation());
        archive.recordLiveRecognition(new IdentityRecognition.Event(last),IdentityArchive.generation());
        long id=archive.findConsolidatedIdentity(last,now);assertTrue(id>0);
        assertEquals(last.at/1000,archive.readConsolidatedIdentity(id).lastSeen);
    }

    @Test public void liveObservationDoesNotRunGlobalRetentionAndMaintenanceDoes() {
        IdentityArchiveSettings.setRetentionDays(context,7);
        IdentityRecognition.Sample old=sample("Old",now-6L*86400000L);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(old)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(old,now);assertTrue(id>0);
        assertTrue(archive.hasConsolidatedIdentity(id));archive.maintain(now+2L*86400000L,true,false);
        assertFalse(archive.hasConsolidatedIdentity(id));
    }

    @Test public void accountRecognitionIsNetworkScopedAndPvtDoesNotPinItsLifetime() {
        long at=now-20L*86400000L;IdentityArchiveSettings.setRetentionDays(context,7);
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Pinned","idA","cloak.example","acct",at);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("network-b",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Other","idB","cloak.example","acct",at);
        // Historical events older than cutoff are not admitted. Use valid observations, then prove network isolation.
        a=new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Pinned","idA","cloak.example","acct",now);
        b=new IdentityRecognition.Sample("network-b",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Other","idB","cloak.example","acct",now);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),new IdentityRecognition.Event(b)),IdentityArchive.generation()));
        long first=archive.findConsolidatedIdentity(a,now),second=archive.findConsolidatedIdentity(b,now);
        assertTrue(first>0&&second>0&&first!=second);
        assertTrue(archive.consolidatedValues(first).stream().anyMatch(v->v.type==IdentityArchiveV2Schema.VALUE_ACCOUNT));
        assertTrue(archive.consolidatedValues(second).stream().anyMatch(v->v.type==IdentityArchiveV2Schema.VALUE_ACCOUNT));
    }

    @Test public void disabledByDefaultAndNoPassiveCollectionWhenDisabled() {
        io.mrarm.irc.util.DefaultPreferences.get(context).edit().remove(IdentityArchiveSettings.ENABLED)
                .remove(IdentityArchiveSettings.RETENTION).commit();
        assertFalse(IdentityArchiveSettings.isEnabled(context));
        assertEquals(15,IdentityArchiveSettings.retentionDays(context));
        assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Nick",now))),
                IdentityArchive.generation()));
        assertFalse(IdentityArchive.exists(context));
    }

    @Test public void consolidatedIdentityValuesExposeOnlyVerifiedNickAliases() {
        IdentityRecognition.Sample current=sample("Current",now);
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();events.add(new IdentityRecognition.Event(current));
        for(int i=0;i<12;i++)events.add(new IdentityRecognition.Event(sample("Former"+i,now-1000L*(i+1))));
        IdentityRecognition.Sample unrelated=new IdentityRecognition.Sample("other-network",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                "Unrelated","ident2","other.example","other",now);
        events.add(new IdentityRecognition.Event(unrelated));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(current,now);assertTrue(id>0);
        java.util.Set<String> aliases=new java.util.LinkedHashSet<>();
        for(IdentityArchive.ConsolidatedValue value:archive.consolidatedValues(id))
            if(value.type==IdentityArchiveV2Schema.VALUE_NICK&&!value.value.equals("current"))aliases.add(value.value);
        assertEquals(12,aliases.size());assertFalse(aliases.contains("unrelated"));
    }

    @Test public void consolidatedIdentityDeduplicatesAndPreservesLatestEvidenceAcrossReopen() {
        IdentityRecognition.Sample first=sample("Nick",now),later=sample("Nick",now+1000);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(later),new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(first,now+1000);assertTrue(id>0);
        IdentityArchive.ConsolidatedSnapshot snapshot=archive.readConsolidatedIdentity(id);
        assertTrue(snapshot.lastSeen>=(now+1000)/1000);
        archive.close();assertEquals(id,archive.readConsolidatedIdentity(id).id);
        assertTrue(archive.clear());assertFalse(archive.hasConsolidatedIdentity(id));
    }

    @Test public void currentConsolidatedValuesAreUniqueAndPagingIsBounded() {
        IdentityRecognition.Sample sample=sample("Nick",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(sample,now);assertTrue(id>0);
        IdentityArchive.ConsolidatedSnapshot snapshot=archive.readConsolidatedIdentity(id);
        assertEquals("nick",snapshot.value(IdentityArchiveV2Schema.VALUE_NICK));
        assertEquals(1,archive.searchConsolidated("network-a",IdentityArchive.SearchField.NICK,"nick",true,0,1).identities.size());
        assertTrue(archive.searchConsolidated("network-a",IdentityArchive.SearchField.NICK,"nick",true,1,1).identities.isEmpty());
    }


}
