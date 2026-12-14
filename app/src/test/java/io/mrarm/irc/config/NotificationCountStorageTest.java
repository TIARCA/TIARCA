package io.mrarm.irc.config;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NotificationCountStorageTest {

    @Test public void serverTabAndInvalidServerAreNotPersistentConversations() {
        UUID server = UUID.randomUUID();
        assertFalse(NotificationCountStorage.isPersistentConversation(server, null));
        assertFalse(NotificationCountStorage.isPersistentConversation(null, "#room"));
        assertTrue(NotificationCountStorage.isPersistentConversation(server, "#room"));
    }

    @Test public void repeatedFirstMessageIdDoesNotDuplicateOrResetCounter() {
        UUID server = UUID.randomUUID();
        try (SQLiteDatabase db = SQLiteDatabase.create(null)) {
            NotificationCountStorage.initializeSchema(db);
            try (SQLiteStatement update = db.compileStatement(NotificationCountStorage.SET_FIRST_MESSAGE_ID);
                 SQLiteStatement insert = db.compileStatement(NotificationCountStorage.INSERT_COUNTER)) {
                NotificationCountStorage.setFirstMessageId(update, insert, server, "#room", "first");
                db.execSQL("UPDATE notification_count SET count=5");
                NotificationCountStorage.setFirstMessageId(update, insert, server, "#room", "later");
                assertCounter(db, server, "#room", 5, "first");
                db.execSQL("UPDATE notification_count SET firstMessageId=NULL");
                NotificationCountStorage.setFirstMessageId(update, insert, server, "#room", "new");
                assertCounter(db, server, "#room", 5, "new");
                NotificationCountStorage.setFirstMessageId(update, insert, server, "#other", "other");
                assertCounter(db, server, "#other", 0, "other");
                UUID another = UUID.randomUUID();
                NotificationCountStorage.setFirstMessageId(update, insert, another, "#room", "another");
                assertCounter(db, another, "#room", 0, "another");
            }
        }
    }

    @Test public void legacyDuplicateRepairKeepsOriginalCountAndMarker() {
        UUID server = UUID.randomUUID();
        try (SQLiteDatabase db = SQLiteDatabase.create(null)) {
            db.execSQL("CREATE TABLE notification_count (server TEXT, channel TEXT, count INTEGER, firstMessageId TEXT)");
            db.setVersion(2);
            db.execSQL("INSERT INTO notification_count VALUES (?, '#room', 9, 'first')", new Object[]{server.toString()});
            db.execSQL("INSERT INTO notification_count VALUES (?, '#room', 4, 'later')", new Object[]{server.toString()});
            db.execSQL("INSERT INTO notification_count VALUES (?, '#other', 2, 'other')", new Object[]{server.toString()});
            NotificationCountStorage.initializeSchema(db);
            assertCounter(db, server, "#room", 9, "first");
            assertCounter(db, server, "#other", 2, "other");
            db.execSQL("INSERT OR IGNORE INTO notification_count VALUES (?, '#room', 99, 'wrong')", new Object[]{server.toString()});
            NotificationCountStorage.initializeSchema(db);
            assertCounter(db, server, "#room", 9, "first");
            assertEquals(2, db.getVersion());
        }
    }

    @Test public void failedHeadRemainsAheadOfResetAndLaterIncrement() {
        NotificationCountStorage.PendingOperations queue = new NotificationCountStorage.PendingOperations();
        List<String> applied = new ArrayList<>();
        boolean[] failOnce = {true};
        queue.add(() -> {
            if (failOnce[0]) {
                failOnce[0] = false;
                throw new IllegalStateException("injected");
            }
            applied.add("increment-before");
        });
        queue.add(() -> applied.add("reset"));
        queue.add(() -> applied.add("increment-after"));
        try {
            queue.drain();
            fail("Expected injected failure");
        } catch (IllegalStateException expected) {}
        assertTrue(applied.isEmpty());
        assertFalse(queue.isEmpty());
        queue.drain();
        assertEquals(Arrays.asList("increment-before", "reset", "increment-after"), applied);
        assertTrue(queue.isEmpty());
    }

    @Test public void failedBatchRollsBackBeforeRetry() {
        UUID server = UUID.randomUUID();
        try (SQLiteDatabase db = SQLiteDatabase.create(null)) {
            NotificationCountStorage.initializeSchema(db);
            db.execSQL("INSERT INTO notification_count VALUES (?, '#room', 3, 'first')",
                    new Object[]{server.toString()});
            Runnable increment = () -> db.execSQL("UPDATE notification_count SET count=count+2");
            try {
                NotificationCountStorage.inTransaction(db, () -> {
                    increment.run();
                    throw new IllegalStateException("injected after first write");
                });
                fail("Expected injected failure");
            } catch (IllegalStateException expected) {}
            assertCounter(db, server, "#room", 3, "first");
            NotificationCountStorage.inTransaction(db, increment);
            assertCounter(db, server, "#room", 5, "first");
        }
    }

    private static void assertCounter(SQLiteDatabase db, UUID server, String channel, int count, String first) {
        try (Cursor cursor = db.rawQuery("SELECT count, firstMessageId FROM notification_count WHERE server=? AND channel=?",
                new String[]{server.toString(), channel})) {
            assertTrue(cursor.moveToFirst());
            assertEquals(count, cursor.getInt(0));
            assertEquals(first, cursor.getString(1));
            assertFalse(cursor.moveToNext());
        }
    }
}
