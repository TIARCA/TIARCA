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

    private IdentityRecognition.Sample noKeySample(String nick,long at,String realname) {
        return new IdentityRecognition.Sample("network-realname",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                nick,"guest","unknown","*",at).withRealname(realname);
    }

    private android.database.sqlite.SQLiteDatabase openArchiveDb() {
        return android.database.sqlite.SQLiteDatabase.openDatabase(
                new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db").getPath(),null,
                android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
    }

    @Test public void realNameValidationPreservesUnicodeSpacingAndRejectsControlsOrOversize() {
        assertTrue(IdentityRecognition.validRealname("  Jöhn Δ  "));
        assertFalse(IdentityRecognition.validRealname("bad\nname"));
        assertFalse(IdentityRecognition.validRealname(new String(new char[257]).replace('\0','x')));
        assertFalse(IdentityRecognition.validRealname("\ud800"));
    }

    @Test public void realNameAtomIsSharedAcrossTenThousandIndependentIdentities() {
        final int count=10_000;
        for(int start=0;start<count;start+=500) {
            java.util.ArrayList<IdentityRecognition.Event> events=new java.util.ArrayList<>();
            for(int i=start;i<Math.min(count,start+500);i++)
                events.add(new IdentityRecognition.Event(noKeySample("guest"+i,now,"Same Name Δ")));
            assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        }
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb();
            android.database.Cursor names=db.rawQuery("SELECT count(*),count(DISTINCT identity_id),"
                    +"min(first_seen),max(last_seen) FROM identity_real_names",null);
            android.database.Cursor atom=db.rawQuery("SELECT count(*) FROM atoms WHERE value=?",new String[]{"Same Name Δ"});
            android.database.Cursor identities=db.rawQuery("SELECT count(*) FROM identities",null)) {
            assertTrue(names.moveToFirst());assertEquals(count,names.getInt(0));assertEquals(count,names.getInt(1));
            assertTrue(atom.moveToFirst());assertEquals(1,atom.getInt(0));
            assertTrue(identities.moveToFirst());assertEquals(count,identities.getInt(0));
        }
    }

    @Test public void repeatedRealNameAssociationAndOutOfOrderTimesAreIdempotent() {
        IdentityRecognition.Sample latest=noKeySample("guest-repeat",now,"  José Δ  ");
        for(int start=0;start<10_000;start+=500) {
            java.util.ArrayList<IdentityRecognition.Event> repeated=new java.util.ArrayList<>();
            for(int i=0;i<500;i++)repeated.add(new IdentityRecognition.Event(latest));
            assertTrue(archive.recordRecognitionBatch(repeated,IdentityArchive.generation()));
        }
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                noKeySample("guest-repeat",now-10_000,"  José Δ  "))),IdentityArchive.generation()));
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                noKeySample("guest-repeat",now+5_000,"Another Name"))),IdentityArchive.generation()));
        long id=archive.findObservationNode(latest);
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb();
            android.database.Cursor rows=db.rawQuery("SELECT a.value,r.first_seen,r.last_seen FROM identity_real_names r"
                    +" JOIN atoms a ON a.id=r.real_name WHERE r.identity_id=? ORDER BY a.value",new String[]{String.valueOf(id)})) {
            assertEquals(2,rows.getCount());
            boolean first=false,second=false;
            while(rows.moveToNext()) {
                String value=rows.getString(0);
                if("  José Δ  ".equals(value)) {
                    first=true;assertEquals(now-10_000,rows.getLong(1));assertEquals(now,rows.getLong(2));
                } else if("Another Name".equals(value)) {
                    second=true;assertEquals(now+5_000,rows.getLong(1));assertEquals(now+5_000,rows.getLong(2));
                }
            }
            assertTrue(first&&second);
            assertEquals(1,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM identity_real_names WHERE identity_id=? AND real_name=(SELECT id FROM atoms WHERE value=?)",
                    new String[]{String.valueOf(id),"  José Δ  "}));
        }
    }

    @Test public void sharedRealNameDoesNotCreateRecognitionCorrelation() {
        IdentityRecognition.Sample alice=noKeySample("guest-alice",now,"Shared Person Name");
        IdentityRecognition.Sample bob=noKeySample("guest-bob",now+1,"Shared Person Name");
        assertTrue(IdentityRecognition.keys(alice).isEmpty());
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(alice),
                new IdentityRecognition.Event(bob)),IdentityArchive.generation()));
        long a=archive.findObservationNode(alice),b=archive.findObservationNode(bob);
        assertNotEquals(a,b);
        assertTrue(archive.findCandidates(bob,64).ids.isEmpty());
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb()) {
            assertEquals(0,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM recognition_keys WHERE p1=(SELECT id FROM atoms WHERE value=?) "
                            +"OR p2=(SELECT id FROM atoms WHERE value=?) OR p3=(SELECT id FROM atoms WHERE value=?)",
                    new String[]{"Shared Person Name","Shared Person Name","Shared Person Name"}));
        }
    }

    @Test public void retentionKeepsPinnedRealNamesAndPrunesUnreferencedAtoms() {
        long day=86_400_000L;
        IdentityRecognition.Sample pinned=noKeySample("guest-pinned",now-31*day,"Pinned Real Name");
        IdentityRecognition.Sample expired=noKeySample("guest-expired",now-31*day,"Expired Real Name");
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(pinned),
                new IdentityRecognition.Event(expired)),IdentityArchive.generation()));
        long pinnedId=archive.findObservationNode(pinned);
        assertTrue(pinnedId>0);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/node/"+pinnedId);
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true,false);
        try(android.database.sqlite.SQLiteDatabase db=openArchiveDb()) {
            assertEquals(1,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM identity_real_names r JOIN atoms a ON a.id=r.real_name "
                            +"WHERE r.identity_id=? AND a.value=?",new String[]{String.valueOf(pinnedId),"Pinned Real Name"}));
            assertEquals(1,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM atoms WHERE value=?",new String[]{"Pinned Real Name"}));
            assertEquals(0,android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM atoms WHERE value=?",new String[]{"Expired Real Name"}));
        }
    }

    @Test public void staleInventoryCannotEnableMaintenanceAfterArchiveGenerationChanges() {
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Nick",now))),
                IdentityArchive.generation()));
        String instance=archive.archiveInstance();
        long previous=IdentityArchive.generation();
        IdentityArchive.invalidatePending();
        assertFalse(archive.finishPrivateInventory(instance,previous));
        assertTrue(archive.needsQuotaPinInventory());
        assertTrue(archive.finishPrivateInventory(instance,IdentityArchive.generation()));
        assertFalse(archive.needsQuotaPinInventory());
    }

    @Test public void archiveExpiryIsOptionalAndIndependentOfRecognitionFreshness() {
        IdentityArchiveSettings.setExpiryDays(context,0);
        long day=86400000L;
        IdentityRecognition.Sample old=sample("Returning",now-31*day);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(old)),
                IdentityArchive.generation()));
        long oldId=archive.findObservationNode(old);
        assertTrue(oldId>0);
        IdentityRecognition.Sample fresh=sample("Returning",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(fresh)),
                IdentityArchive.generation()));
        long freshId=archive.findObservationNode(fresh);
        assertTrue(freshId>0);
        assertNotEquals(oldId,freshId);
        assertFalse(archive.findCandidates(fresh,64).ids.contains(oldId));
        archive.maintain(now,true,false);
        assertNotNull(archive.readIdentity(oldId));
        assertEquals(2,archive.searchLocal("network-a",IdentityArchive.SearchField.NICK,"Returning",now,0,50).observations.size());
        IdentityArchiveSettings.setExpiryDays(context,30);
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true,false);
        assertNull(archive.readIdentity(oldId));
        assertNotNull(archive.readIdentity(freshId));
    }

    @Test public void accountOnlyObservationIsArchivedWithoutRevivingAnExpiredAnchor() {
        IdentityArchiveSettings.setExpiryDays(context,0);
        long old=now-31L*86400000L;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("network-a",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick",null,null,"acct",old);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),
                IdentityArchive.generation()));
        long previous=archive.findAccountAnchor("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"acct").id;
        archive.maintain(now,true,false);
        assertNull(archive.findAccountAnchor("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"acct"));
        assertNotNull(archive.readAccountAnchor(previous));
        IdentityRecognition.Sample fresh=new IdentityRecognition.Sample("network-a",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick",null,null,"acct",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(fresh)),
                IdentityArchive.generation()));
        long current=archive.findAccountAnchor("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"acct").id;
        assertNotEquals(previous,current);
        assertEquals(2,archive.searchLocal("network-a",IdentityArchive.SearchField.ACCOUNT,"acct",now,0,50).accounts.size());
        IdentityArchiveSettings.setExpiryDays(context,30);
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true,false);
        assertNull(archive.readAccountAnchor(previous));
        assertNotNull(archive.readAccountAnchor(current));
    }

    @Test public void importingReservesRetiredAccountIdsEvenWithAnOlderSequence() throws Exception {
        IdentityArchiveSettings.setExpiryDays(context,0);
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("network-a",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick",null,null,"old-account",now-31L*86400000L);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),
                IdentityArchive.generation()));
        long old=archive.findAccountAnchor("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"old-account").id;
        archive.maintain(now,true,false);
        java.io.File staged=java.io.File.createTempFile("identity-sequence-", ".db",context.getNoBackupFilesDir());
        try {
            archive.snapshotTo(staged);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    staged.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                db.execSQL("UPDATE sqlite_sequence SET seq=0 WHERE name='account_anchors'");
            }
            assertTrue(archive.clear());
            assertTrue(IdentityArchiveImport.begin());
            try {archive.replaceFrom(staged,Collections.emptySet());}
            finally {IdentityArchiveImport.end();}
            IdentityRecognition.Sample fresh=new IdentityRecognition.Sample("network-a",
                    io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick",null,null,"new-account",now);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(fresh)),
                    IdentityArchive.generation()));
            assertTrue(archive.findAccountAnchor("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"new-account").id>old);
            assertNotNull(archive.readAccountAnchor(old));
        } finally {staged.delete();}
    }

    private static void convertToV22(java.io.File file) {
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.beginTransaction();
            try {
                db.execSQL("ALTER TABLE identity_aliases RENAME TO identity_aliases_v23");
                db.execSQL("DROP INDEX IF EXISTS identity_alias_expiry");
                db.execSQL("DROP INDEX IF EXISTS identity_alias_lookup");
                db.execSQL("CREATE TABLE identity_aliases(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                        +"nick INTEGER NOT NULL REFERENCES atoms(id),mask_id INTEGER NOT NULL REFERENCES technical_masks(id),"
                        +"nick_key INTEGER NOT NULL REFERENCES atoms(id),account_key INTEGER NOT NULL REFERENCES atoms(id),"
                        +"first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                        +"PRIMARY KEY(identity_id,mask_id,nick_key),UNIQUE(mask_id,nick_key,account_key)) WITHOUT ROWID");
                db.execSQL("INSERT INTO identity_aliases SELECT * FROM identity_aliases_v23");
                db.execSQL("DROP TABLE identity_aliases_v23");
                db.execSQL("CREATE INDEX identity_alias_expiry ON identity_aliases(last_seen)");
                db.execSQL("DROP TABLE IF EXISTS archived_account_anchors");
                db.setVersion(22);
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
        }
    }

    private static void convertToV23(java.io.File file) {
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE IF EXISTS identity_real_names");
            db.setVersion(23);
        }
    }

    @Test public void existingV22ArchiveUpgradesWithoutLosingIdentities() {
        IdentityRecognition.Sample sample=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(sample);
        archive.close();
        convertToV22(new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db"));
        assertNotNull(archive.readIdentity(id));
        assertEquals(id,archive.findObservationNode(sample));
    }

    @Test public void exportedV22ArchiveCanBeImportedAfterMigration() throws Exception {
        IdentityRecognition.Sample sample=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(sample);
        java.io.File snapshot=java.io.File.createTempFile("legacy-identity-", ".db",context.getCacheDir());
        java.io.File prepared=null;
        try {
            archive.snapshotTo(snapshot);
            convertToV22(snapshot);
            java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(data);
                java.io.FileInputStream input=new java.io.FileInputStream(snapshot)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("identity.sqlite"));
                byte[] buffer=new byte[4096];int count;
                while((count=input.read(buffer))!=-1)zip.write(buffer,0,count);
                zip.closeEntry();
            }
            prepared=IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(data.toByteArray()));
            IdentityArchiveImport.validate(prepared);
            assertTrue(IdentityArchiveImport.begin());
            try {archive.replaceFrom(prepared,Collections.emptySet());}
            finally {IdentityArchiveImport.end();}
            assertNotNull(archive.readIdentity(id));
            assertEquals(id,archive.findObservationNode(sample));
        } finally {
            snapshot.delete();
            if(prepared!=null)IdentityArchiveImport.discard(prepared);
        }
    }

    @Test public void exportedV23ArchiveMigratesRealNameTablesWithoutLosingData() throws Exception {
        IdentityRecognition.Sample sample=sample("Legacy",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(sample);
        java.io.File snapshot=java.io.File.createTempFile("legacy-v23-identity-", ".db",context.getCacheDir());
        java.io.File prepared=null;
        try {
            archive.snapshotTo(snapshot);
            convertToV23(snapshot);
            java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(data);
                java.io.FileInputStream input=new java.io.FileInputStream(snapshot)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("identity.sqlite"));
                byte[] buffer=new byte[4096];int count;
                while((count=input.read(buffer))!=-1)zip.write(buffer,0,count);
                zip.closeEntry();
            }
            prepared=IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(data.toByteArray()));
            IdentityArchiveImport.validate(prepared);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    prepared.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor version=db.rawQuery("SELECT count(*) FROM identity_real_names",null)) {
                assertEquals(24,db.getVersion());assertTrue(version.moveToFirst());assertEquals(0,version.getInt(0));
            }
            assertTrue(IdentityArchiveImport.begin());
            try {archive.replaceFrom(prepared,Collections.emptySet());}
            finally {IdentityArchiveImport.end();}
            assertNotNull(archive.readIdentity(id));
            assertEquals(id,archive.findObservationNode(sample));
        } finally {
            snapshot.delete();
            if(prepared!=null)IdentityArchiveImport.discard(prepared);
        }
    }

    @Test public void sizeLimitKeepsPinnedAndRecentIdentities() {
        long day=86400000L;
        IdentityRecognition.Sample pinned=sample("Pinned",now-3*day);
        IdentityRecognition.Sample old=sample("Old",now-2*day);
        IdentityRecognition.Sample recent=sample("Recent",now);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(pinned),
                new IdentityRecognition.Event(old),new IdentityRecognition.Event(recent)),IdentityArchive.generation()));
        long pinnedId=archive.findObservationNode(pinned),oldId=archive.findObservationNode(old),recentId=archive.findObservationNode(recent);
        assertTrue(pinnedId>0&&oldId>0&&recentId>0);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/node/"+pinnedId);
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            String payload=new String(new char[1_200_000]).replace('\0','x');
            db.execSQL("INSERT INTO unassigned_observations(mask_id,nick,account,first_seen,last_seen)"
                    +" SELECT id,?,'',?,? FROM technical_masks LIMIT 1",new Object[]{payload,now,now});
        }
        assertEquals(0,IdentityArchiveSettings.sizeLimitMb(context));
        IdentityArchiveSettings.setSizeLimitMb(context,1);
        // A quota must not run before local PVT ownership was inventoried.
        archive.maintain(now,true,false);
        assertNotNull(archive.readIdentity(oldId));
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true,false);
        assertNotNull(archive.readIdentity(pinnedId));
        assertNull(archive.readIdentity(oldId));
        assertNotNull(archive.readIdentity(recentId));
    }

    @Test public void privateOwnerWithoutRecognitionKeysIsStillRetained() {
        IdentityRecognition.Sample unkeyed=new IdentityRecognition.Sample("other",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Guest1","guest","localhost","*",now-31L*86400000L);
        assertTrue(IdentityRecognition.keys(unkeyed).isEmpty());
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(unkeyed)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(unkeyed);
        assertTrue(id>0);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/node/"+id);
        assertTrue(archive.retained(id));
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true,false);
        assertNotNull(archive.readIdentity(id));
        archive.reconcilePrivateOwners("server",Collections.emptySet());
        archive.maintain(now,true,false);
        assertNull(archive.readIdentity(id));
    }

    @Test public void snapshotContainsCommittedArchiveAndDoesNotStopSubsequentWrites() throws Exception {
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(
                new IdentityRecognition.Event(sample("Alice",now))),IdentityArchive.generation()));
        java.io.File copy=java.io.File.createTempFile("identity-test-", ".db",context.getCacheDir());
        try {
            archive.snapshotTo(copy);
            try(android.database.sqlite.SQLiteDatabase database=android.database.sqlite.SQLiteDatabase.openDatabase(
                    copy.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor cursor=database.rawQuery("SELECT count(*) FROM observed_nodes",null)) {
                assertTrue(cursor.moveToFirst());assertEquals(1,cursor.getInt(0));
            }
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(
                    new IdentityRecognition.Event(sample("Bob",now+1))),IdentityArchive.generation()));
            assertTrue(archive.findObservationNode(sample("Bob",now+1))>0);
        } finally {assertTrue(copy.delete());}
    }

    @Test public void validatedReplacementPreservesArchiveOnFailureAndInvalidatesQueuedWrites() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        java.io.File valid=java.io.File.createTempFile("identity-import-test-", ".db",context.getNoBackupFilesDir());
        java.io.File invalid=java.io.File.createTempFile("identity-import-bad-", ".db",context.getNoBackupFilesDir());
        try {
            archive.snapshotTo(valid);
            IdentityArchiveImport.validate(valid);
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(invalid)){out.write(new byte[]{1,2,3});}
            assertTrue(IdentityArchiveImport.begin());
            try {
                try {archive.replaceFrom(invalid,Collections.emptySet());fail("invalid archive accepted");}
                catch(java.io.IOException expected) {assertTrue(archive.findObservationNode(alice)>0);}
                long previous=IdentityArchive.generation();
                archive.replaceFrom(valid,Collections.emptySet());
                assertTrue(IdentityArchive.generation()>previous);
                assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),previous));
                assertTrue(archive.findObservationNode(alice)>0);
            } finally {IdentityArchiveImport.end();}
        } finally {valid.delete();invalid.delete();}
    }

    @Test public void exportedZipCanBePreparedAndExtraEntriesAreRejected() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long id=archive.findObservationNode(alice);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/node/"+id);
        assertTrue(archive.retained(id));
        java.io.File snapshot=java.io.File.createTempFile("identity-zip-test-", ".db",context.getCacheDir());
        java.io.File imported=null;
        try {
            archive.snapshotTo(snapshot);
            java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(data);
                java.io.FileInputStream input=new java.io.FileInputStream(snapshot)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("identity.sqlite"));
                byte[] buffer=new byte[4096];int n;while((n=input.read(buffer))!=-1)zip.write(buffer,0,n);
                zip.closeEntry();
            }
            imported=IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(data.toByteArray()));
            assertTrue(IdentityArchiveImport.begin());
            try {archive.replaceFrom(imported,Collections.emptySet());} finally {IdentityArchiveImport.end();}
            assertTrue(archive.retained(id));
            java.io.ByteArrayOutputStream invalid=new java.io.ByteArrayOutputStream();
            try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(invalid)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("identity.sqlite"));zip.write(1);zip.closeEntry();
                zip.putNextEntry(new java.util.zip.ZipEntry("../other"));zip.write(2);zip.closeEntry();
            }
            try {IdentityArchiveImport.prepare(context,new java.io.ByteArrayInputStream(invalid.toByteArray()));fail("unexpected ZIP entry accepted");}
            catch(java.io.IOException expected) {assertTrue(archive.retained(id));}
        } finally {snapshot.delete();IdentityArchiveImport.discard(imported);}
    }

    @Test public void olderSnapshotDoesNotReuseIdentityOrAccountIds() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        java.io.File older=java.io.File.createTempFile("identity-old-", ".db",context.getNoBackupFilesDir());
        try {
            archive.snapshotTo(older);
            IdentityRecognition.Sample later=new IdentityRecognition.Sample("network-b",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                    "Bob","identBob","hostB.example","accountBob",now+1);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(later)),IdentityArchive.generation()));
            long laterNode=archive.findObservationNode(later);
            long laterAccount=archive.findAccountAnchor("network-b",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"accountBob").id;
            long orphanNode=laterNode+100,orphanAccount=laterAccount+100;
            java.util.Set<String> owners=new java.util.HashSet<>();
            owners.add(archive.archiveInstance()+"/node/"+orphanNode);
            owners.add(archive.archiveInstance()+"/account/"+orphanAccount);
            assertTrue(IdentityArchiveImport.begin());
            try {archive.replaceFrom(older,owners);} finally {IdentityArchiveImport.end();}
            IdentityRecognition.Sample future=new IdentityRecognition.Sample("network-c",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                    "Charlie","identCharlie","hostC.example","accountCharlie",now+2);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(future)),IdentityArchive.generation()));
            assertTrue(archive.findObservationNode(future)>orphanNode);
            assertTrue(archive.findAccountAnchor("network-c",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"accountCharlie").id>orphanAccount);
        } finally {IdentityArchiveImport.discard(older);}
    }

    @Test public void conflictingIdsCannotReplaceCurrentArchive() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        long id=archive.findObservationNode(alice);
        java.io.File staged=java.io.File.createTempFile("identity-conflict-", ".db",context.getNoBackupFilesDir());
        try {
            archive.snapshotTo(staged);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    staged.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                db.execSQL("UPDATE identities SET first_seen=first_seen+1 WHERE id=?",new Object[]{id});
            }
            assertTrue(IdentityArchiveImport.begin());
            try {try {archive.replaceFrom(staged,Collections.emptySet());fail("conflicting identity accepted");}
                 catch(java.io.IOException expected) {assertEquals(id,archive.findObservationNode(alice));}}
            finally {IdentityArchiveImport.end();}
        } finally {IdentityArchiveImport.discard(staged);}
    }

    @Test public void foreignArchiveCannotTakeOverExistingPrivateHistoryOwner() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        String oldNamespace=archive.archiveInstance();long oldNode=archive.findObservationNode(alice);
        java.io.File foreign=java.io.File.createTempFile("identity-foreign-", ".db",context.getNoBackupFilesDir());
        try {
            archive.snapshotTo(foreign);assertTrue(archive.clear());
            IdentityRecognition.Sample bob=sample("Bob",now+1);
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(bob)),IdentityArchive.generation()));
            String current=archive.archiveInstance();assertNotEquals(oldNamespace,current);
            assertTrue(IdentityArchiveImport.begin());
            try {
                try {archive.replaceFrom(foreign,Collections.singleton(oldNamespace+"/node/"+oldNode));fail("foreign PVT owner accepted");}
                catch(IdentityArchiveImport.PrivateHistoryConflict expected) {assertEquals(current,archive.archiveInstance());}
            } finally {IdentityArchiveImport.end();}
        } finally {IdentityArchiveImport.discard(foreign);}
    }

    @Test public void foreignArchiveCannotTakeOverExistingPrivateSession() throws Exception {
        IdentityRecognition.Sample alice=sample("Alice",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(alice)),IdentityArchive.generation()));
        String oldNamespace=archive.archiveInstance();long oldNode=archive.findObservationNode(alice);
        String session="session/"+java.util.UUID.randomUUID();
        java.io.File foreign=java.io.File.createTempFile("identity-session-", ".db",context.getNoBackupFilesDir());
        try {
            archive.snapshotTo(foreign);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    foreign.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                db.execSQL("INSERT INTO private_session_links(server,session,owner) VALUES(?,?,?)",
                        new Object[]{"server",session,oldNamespace+"/node/"+oldNode});
            }
            assertTrue(archive.clear());
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Bob",now+1))),IdentityArchive.generation()));
            String current=archive.archiveInstance();
            assertTrue(IdentityArchiveImport.begin());
            try {
                try {archive.replaceFrom(foreign,Collections.singleton(session));fail("foreign PVT session accepted");}
                catch(IdentityArchiveImport.PrivateHistoryConflict expected) {assertEquals(current,archive.archiveInstance());}
            } finally {IdentityArchiveImport.end();}
        } finally {IdentityArchiveImport.discard(foreign);}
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

    @Test public void liveColorDoesNotNeedTheNextObservationOrRefreshItsDates() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=sample("Alice",now-10000).withScope("live-one");
        long id=archive.liveColorId(first,g);
        assertTrue(id>0);
        IdentityRecognition.Sample latest=sample("Alice",now).withScope("live-one");
        assertNull(archive.historicalAppearance(latest,now,now));
        assertEquals(id,archive.liveColorId(latest,g));
        assertEquals(first.at,archive.readIdentity(archive.findObservationNode(first)).lastSeen);
        assertEquals(0,archive.liveColorId(latest,g-1));
        assertEquals(0,archive.liveColorId(sample("Alice",now),g));
    }

    @Test public void historicalAppearanceRequiresWholeVerifiedInterval(){
        IdentityRecognition.Sample first=sample("Alice",now-20000),last=sample("Alice",now-10000);
        archive.recordLiveRecognition(new IdentityRecognition.Event(first),IdentityArchive.generation());
        archive.recordLiveRecognition(new IdentityRecognition.Event(last),IdentityArchive.generation());
        IdentityRecognition.Sample middle=sample("Alice",now-15000);
        String[] result=archive.historicalAppearance(middle,first.at,last.at);
        assertNotNull(result);
        assertNull(result[0]);
        assertEquals(archive.findObservationNode(middle),Long.parseLong(result[1]));
        String[] photoOnly=archive.historicalAppearance(middle,first.at,last.at,false);
        assertNull(photoOnly[0]);
        assertNull(photoOnly[1]);
        assertNull(archive.historicalAppearance(middle,first.at-1,last.at));
        assertNull(archive.historicalAppearance(middle,first.at,last.at+1));
    }

    @Test public void recordingDoesNotRunGlobalRetentionAndExplicitMaintenanceStillDoes() {
        IdentityRecognition.Sample old=sample("Old",now-31L*86400000L);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(old)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(old);
        assertTrue(id>0);
        assertNotNull(archive.readIdentity(id));
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true);
        assertNull(archive.readIdentity(id));
    }

    @Test public void accountPinRetainsOnlyMatchingNetworkAndMapping() {
        long at=now-31L*86400000L;
        IdentityRecognition.Sample retained=sample("Pinned",at);
        IdentityRecognition.Sample other=new IdentityRecognition.Sample("network-b",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Other","ident123","cloak.example","acct",at);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(retained),
                new IdentityRecognition.Event(other)),IdentityArchive.generation()));
        long a=archive.findObservationNode(retained),b=archive.findObservationNode(other);
        assertTrue(a>0&&b>0&&a!=b);
        IdentityArchive.AccountAnchor account=archive.findAccountAnchor("network-a",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"acct");
        assertNotNull(account);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/account/"+account.id);
        assertTrue(archive.retained(a));
        assertFalse(archive.retained(b));
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
        archive.maintain(now,true);
        assertNotNull(archive.readIdentity(a));
        assertNull(archive.readIdentity(b));
    }

    @Test public void disabledByDefaultAndNoPassiveCollectionWhenDisabled() {
        io.mrarm.irc.util.DefaultPreferences.get(context).edit().remove(IdentityArchiveSettings.ENABLED)
                .remove(IdentityArchiveSettings.RETENTION).commit();
        assertFalse(IdentityArchiveSettings.isEnabled(context));
        assertEquals(30,IdentityArchiveSettings.retentionDays(context));
        assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Nick",now))),
                IdentityArchive.generation()));
        assertFalse(IdentityArchive.exists(context));
    }

    @Test public void moderationAliasesUseRecentVerifiedNodesRatherThanVolatileCache() {
        IdentityRecognition.Sample current=sample("Current",now);
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        events.add(new IdentityRecognition.Event(current));
        for (int i=0;i<12;i++)
            events.add(new IdentityRecognition.Event(sample("Former"+i,now-1000L*(i+1))));
        events.add(new IdentityRecognition.Event(sample("Expired",now-86_400_001L)));
        IdentityRecognition.Sample unrelated=new IdentityRecognition.Sample("other-network",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Unrelated","ident2","other.example","other",now);
        events.add(new IdentityRecognition.Event(unrelated));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long node=archive.findObservationNode(current);
        assertTrue(node>0);
        IdentityArchive.Candidates component=archive.relatedComplete(node,now);
        assertTrue(component.complete);
        archive.close();
        List<String> aliases=archive.recentModerationAliases(component.ids,"Current",now,512);
        assertEquals(12,aliases.size());
        for (int i=0;i<12;i++) assertEquals("Former"+i,aliases.get(i));
        assertFalse(aliases.contains("Expired"));assertFalse(aliases.contains("Unrelated"));
    }

    @Test public void deduplicatesAndPreservesTimeAcrossReopen() {
        IdentityRecognition.Sample first=sample("Nick",now);
        IdentityRecognition.Sample later=sample("Nick",now+1000);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(later),
                new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long id=archive.findObservationNode(first);
        assertTrue(id>0);
        assertEquals(1,archive.readIdentity(id).masks.size());
        assertEquals(now,archive.readIdentity(id).masks.get(0).firstSeen);
        assertEquals(now+1000,archive.readIdentity(id).masks.get(0).lastSeen);
        archive.close();
        assertEquals(id,archive.readIdentity(id).id);
        assertTrue(archive.clear());
        assertNull(archive.readIdentity(id));
    }

    @Test public void currentMaskIsSingletonAndPagingNeverInventsMoreRows() {
        IdentityRecognition.Sample s=sample("Nick",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(s)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(s);
        IdentityArchive.Snapshot snapshot=archive.readIdentity(id);
        assertTrue(snapshot.complete);
        assertEquals(1,snapshot.masks.size());
        assertEquals("Nick",snapshot.masks.get(0).nick);
        assertEquals(snapshot.masks.get(0).nick,archive.readMasks(id,0,1).get(0).nick);
        assertTrue(archive.readMasks(id,1,1).isEmpty());
    }
}
