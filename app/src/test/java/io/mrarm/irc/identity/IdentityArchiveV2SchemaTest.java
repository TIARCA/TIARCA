package io.mrarm.irc.identity;

import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityArchiveV2SchemaTest {
    @Test public void keysAreUniqueAcrossIdentityAndOnlyIeV2KindsAreAllowed() {
        SQLiteDatabase db=SQLiteDatabase.create(null);
        db.setForeignKeyConstraintsEnabled(true);
        try {
            IdentityArchiveV2Schema.create(db);
            db.execSQL("INSERT INTO ie2_networks(id,name) VALUES(1,'one')");
            db.execSQL("INSERT INTO ie2_identities(id,network_id) VALUES(1,1),(2,1)");
            db.execSQL("INSERT INTO ie2_atoms(id,value) VALUES(1,'RFC1459'),(2,'Alice'),(3,'ident')");
            db.execSQL("INSERT INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                    + " VALUES(1,3,1,2,3,1,100)");
            try {
                db.execSQL("INSERT INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                        + " VALUES(1,3,1,2,3,2,101)");
                fail("A recognition key must identify only one consolidated identity");
            } catch(SQLiteConstraintException expected) {}
            for(int removed:new int[]{6,10})try {
                db.execSQL("INSERT INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                        + " VALUES(1,"+removed+",1,2,3,2,101)");
                fail("Removed IEv2 recognition kind accepted: "+removed);
            } catch(SQLiteConstraintException expected) {}
        } finally {db.close();}
    }

    @Test public void arityTwoUsesProtectedAtomZeroAndKeysCannotCrossNetworks() {
        SQLiteDatabase db=SQLiteDatabase.create(null);
        db.setForeignKeyConstraintsEnabled(true);
        try {
            IdentityArchiveV2Schema.create(db);
            db.execSQL("INSERT INTO ie2_networks(id,name) VALUES(1,'one'),(2,'two')");
            db.execSQL("INSERT INTO ie2_identities(id,network_id) VALUES(1,1),(2,2)");
            db.execSQL("INSERT INTO ie2_atoms(id,value) VALUES(1,'host.example'),(2,'ident')");
            db.execSQL("INSERT INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                    + " VALUES(1,7,1,2,0,1,100)");
            try {
                db.execSQL("INSERT INTO ie2_recognition_keys(network_id,kind,p1,p2,p3,identity_id,last_seen)"
                        + " VALUES(1,7,1,2,0,2,100)");
                fail("Identity/network foreign key mismatch accepted");
            } catch(SQLiteConstraintException expected) {}
            try {
                db.execSQL("DELETE FROM ie2_atoms WHERE id=0");
                fail("Reserved atom zero was deleted");
            } catch(SQLiteConstraintException expected) {}
            try {
                db.execSQL("UPDATE ie2_atoms SET value='changed' WHERE id=0");
                fail("Reserved atom zero was changed");
            } catch(SQLiteConstraintException expected) {}
        } finally {db.close();}
    }

    @Test public void expiredEvidenceStartsANewIdentityAndOutOfOrderEventsDoNotRewindTime() {
        SQLiteDatabase db=SQLiteDatabase.create(null);
        db.setForeignKeyConstraintsEnabled(true);
        try {
            IdentityArchiveV2Schema.create(db);
            IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Alice","abcdef","host-a","*",10_000);
            db.beginTransaction();
            long oldId;
            try {oldId=IdentityArchiveV2Store.observe(db,first,0);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            IdentityRecognition.Sample renewed=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Alice","abcdef","host-a","*",100_000);
            db.beginTransaction();
            long newId;
            try {newId=IdentityArchiveV2Store.observe(db,renewed,50_000);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            assertNotEquals(oldId,newId);
            IdentityRecognition.Sample late=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Alice","abcdef","host-a","*",70_000);
            db.beginTransaction();
            try {assertEquals(newId,IdentityArchiveV2Store.observe(db,late,50_000));db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            try(android.database.Cursor c=db.rawQuery("SELECT min(last_seen),max(last_seen) FROM ie2_recognition_keys WHERE identity_id=?",
                    new String[]{Long.toString(newId)})) {
                assertTrue(c.moveToFirst());assertEquals(100,c.getLong(0));assertEquals(100,c.getLong(1));
            }
            db.beginTransaction();
            try {IdentityArchiveV2Store.prune(db,50_000);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            try(android.database.Cursor c=db.rawQuery("SELECT count(*) FROM ie2_identities",null)) {
                assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));
            }
        } finally {db.close();}
    }

    @Test public void removingIdentifierValueDeletesItsDependentKeysWithoutSplittingOrReviving() {
        SQLiteDatabase db=SQLiteDatabase.create(null);
        db.setForeignKeyConstraintsEnabled(true);
        try {
            IdentityArchiveV2Schema.create(db);
            IdentityRecognition.Sample sample=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Alice","abcdef","host-a",null,100_000);
            db.beginTransaction();long original;
            try {original=IdentityArchiveV2Store.observe(db,sample,0);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            db.beginTransaction();
            try {assertTrue(IdentityArchiveV2Store.removeValue(db,original,IdentityArchiveV2Schema.VALUE_IDENT,"abcdef"));
                db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            assertEquals(0,IdentityArchiveV2Store.find(db,sample,0));
            try(android.database.Cursor cleanup=db.rawQuery("SELECT owner FROM ie2_pending_pvt_cleanup WHERE owner=?",
                    new String[]{ownerFor(db, original)})) {
                assertTrue(cleanup.moveToFirst());
            }
            db.beginTransaction();long replacement;
            try {replacement=IdentityArchiveV2Store.observe(db,sample,0);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            assertTrue(replacement>original);
        } finally {db.close();}
    }

    @Test public void expiryQueuesIdentityOwnerCleanupBeforeDeletingTheIdentity() {
        SQLiteDatabase db=SQLiteDatabase.create(null);
        db.setForeignKeyConstraintsEnabled(true);
        try {
            IdentityArchiveV2Schema.create(db);
            IdentityRecognition.Sample sample=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Alice","abcdef","host-a",null,100_000);
            db.beginTransaction();long id;
            try {id=IdentityArchiveV2Store.observe(db,sample,0);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            db.beginTransaction();
            try {IdentityArchiveV2Store.prune(db,101_000);db.setTransactionSuccessful();}
            finally {db.endTransaction();}
            try(android.database.Cursor cleanup=db.rawQuery("SELECT owner FROM ie2_pending_pvt_cleanup WHERE owner=?",
                    new String[]{ownerFor(db, id)})) {assertTrue(cleanup.moveToFirst());}
            try(android.database.Cursor absent=db.rawQuery("SELECT 1 FROM ie2_identities WHERE id=?",
                    new String[]{Long.toString(id)})) {assertFalse(absent.moveToFirst());}
        } finally {db.close();}
    }

    private static String ownerFor(SQLiteDatabase db, long id) {
        try (android.database.Cursor cursor = db.rawQuery(
                "SELECT instance||'/identity/'||? FROM ie2_metadata WHERE id=1",
                new String[]{Long.toString(id)})) {
            assertTrue(cursor.moveToFirst());
            return cursor.getString(0);
        }
    }
}
