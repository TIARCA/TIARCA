package io.mrarm.chatlib.android.storage;

import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import android.content.Context;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.Date;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SQLiteMiscStorageTest {
    private File path() {
        Context context = ApplicationProvider.getApplicationContext();
        return new File(context.getCacheDir(), "channel-metadata-" + UUID.randomUUID() + ".db");
    }

    @Test public void repairsMissingTableAtCurrentVersionAndStoresTopicWithoutPriorRead() throws Exception {
        File path = path();
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(path, null)) {
            db.setVersion(2);
        }
        SQLiteMiscStorage storage = new SQLiteMiscStorage(path);
        try {
            SQLiteChannelDataStorage channels = new SQLiteChannelDataStorage(storage);
            channels.updateTopic("#room", "hello", null, new Date(123000)).get();
            assertEquals("hello", channels.getOrCreateChannelData("#room").get().getTopic());
            channels.updateTopic("#room", null, null, null).get();
            assertNull(channels.getOrCreateChannelData("#room").get().getTopic());
        } finally {
            storage.close();
            SQLiteDatabase.deleteDatabase(path);
        }
    }

    @Test public void closeDrainsQueuedWritesAndIsIdempotent() throws Exception {
        File path = path();
        SQLiteMiscStorage storage = new SQLiteMiscStorage(path);
        SQLiteChannelDataStorage channels = new SQLiteChannelDataStorage(storage);
        java.util.concurrent.Future<Void> pending = channels.updateTopic("#room", "saved", null, null);
        storage.close();
        pending.get();
        storage.close();
        try {
            channels.updateTopic("#room", "too late", null, null);
            fail("Closed storage accepted write");
        } catch (IllegalStateException expected) {}
        SQLiteMiscStorage reopened = new SQLiteMiscStorage(path);
        try {
            assertEquals("saved", new SQLiteChannelDataStorage(reopened)
                    .getOrCreateChannelData("#room").get().getTopic());
            try (android.database.Cursor row = reopened.getDatabase().rawQuery(
                    "SELECT topic_set_by, topic_set_on FROM channel_data WHERE channel = ?",
                    new String[]{"#room"})) {
                assertTrue(row.moveToFirst());
                assertTrue(row.isNull(0));
                assertTrue(row.isNull(1));
            }
        } finally {
            reopened.close();
            SQLiteDatabase.deleteDatabase(path);
        }
    }

    @Test public void topicMetadataRoundTripsOnInsertAndUpdate() throws Exception {
        File path = path();
        SQLiteMiscStorage storage = new SQLiteMiscStorage(path);
        try {
            SQLiteChannelDataStorage channels = new SQLiteChannelDataStorage(storage);
            assertNull(channels.getOrCreateChannelData("#empty").get());
            assertNull(channels.getOrCreateChannelData("#empty").get().getTopic());
            io.mrarm.chatlib.dto.MessageSenderInfo sender =
                    new io.mrarm.chatlib.dto.MessageSenderInfo("Alice", "ident", "host", null, null);
            for (String channel : new String[]{"#empty", "#new"}) {
                channels.updateTopic(channel, "topic 'quoted'", sender, new Date(123456)).get();
                io.mrarm.chatlib.irc.ChannelDataStorage.StoredData data =
                        channels.getOrCreateChannelData(channel).get();
                assertEquals("topic 'quoted'", data.getTopic());
                assertEquals("Alice", data.getTopicSetBy().getNick());
                assertEquals("ident", data.getTopicSetBy().getUser());
                assertEquals("host", data.getTopicSetBy().getHost());
                assertEquals(new Date(123000), data.getTopicSetOn());
                channels.updateTopic(channel, null, null, null).get();
                data = channels.getOrCreateChannelData(channel).get();
                assertNull(data.getTopic());
                assertNull(data.getTopicSetBy());
                assertEquals(new Date(0), data.getTopicSetOn());
            }
        } finally {
            storage.close();
            SQLiteDatabase.deleteDatabase(path);
        }
    }

    @Test public void newerSchemaIsNotDropped() throws Exception {
        File path = path();
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(path, null)) {
            db.execSQL("CREATE TABLE channel_data (channel TEXT)");
            db.execSQL("INSERT INTO channel_data VALUES ('keep')");
            db.setVersion(3);
        }
        try {
            new SQLiteMiscStorage(path);
            fail("Future schema accepted");
        } catch (IllegalStateException expected) {}
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null,
                SQLiteDatabase.OPEN_READONLY);
             android.database.Cursor rows = db.rawQuery("SELECT channel FROM channel_data", null)) {
            assertEquals(3, db.getVersion());
            assertTrue(rows.moveToFirst());
            assertEquals("keep", rows.getString(0));
        } finally { SQLiteDatabase.deleteDatabase(path); }
    }
}
