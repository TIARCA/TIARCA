package io.mrarm.chatlib.android.storage;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.Date;
import java.util.concurrent.Future;

import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.irc.ChannelDataStorage;

import static io.mrarm.chatlib.android.storage.contract.ChannelDataContract.ChannelEntry.*;

public class SQLiteChannelDataStorage implements ChannelDataStorage {
    private static final String CHANNEL = COLUMN_NAME_CHANNEL + "=?";
    private final SQLiteMiscStorage storage;

    public SQLiteChannelDataStorage(SQLiteMiscStorage storage) {
        this.storage = storage;
    }

    @Override
    public Future<StoredData> getOrCreateChannelData(String channel) {
        return storage.queue(() -> {
            SQLiteDatabase db = storage.getDatabase();
            try (Cursor cursor = db.query(TABLE_NAME,
                    new String[]{COLUMN_NAME_TOPIC, COLUMN_NAME_TOPIC_SET_BY, COLUMN_NAME_TOPIC_SET_ON},
                    CHANNEL, new String[]{channel}, null, null, null)) {
                if (cursor.moveToFirst())
                    return new StoredData(cursor.getString(0),
                            MessageStorageHelper.deserializeSenderInfo(cursor.getString(1), null),
                            new Date(cursor.getLong(2) * 1000L));
            }
            ContentValues values = new ContentValues();
            values.put(COLUMN_NAME_CHANNEL, channel);
            db.insertOrThrow(TABLE_NAME, null, values);
            return null;
        });
    }

    @Override
    public Future<Void> updateTopic(String channel, String topic, MessageSenderInfo setBy, Date setOn) {
        return storage.queue(() -> {
            SQLiteDatabase db = storage.getDatabase();
            ContentValues values = new ContentValues();
            values.put(COLUMN_NAME_TOPIC, topic);
            values.put(COLUMN_NAME_TOPIC_SET_BY,
                    setBy == null ? null : MessageStorageHelper.serializeSenderInfo(setBy));
            if (setOn == null) values.putNull(COLUMN_NAME_TOPIC_SET_ON);
            else values.put(COLUMN_NAME_TOPIC_SET_ON, setOn.getTime() / 1000L);
            if (db.update(TABLE_NAME, values, CHANNEL, new String[]{channel}) == 0) {
                values.put(COLUMN_NAME_CHANNEL, channel);
                db.insertOrThrow(TABLE_NAME, null, values);
            }
            return null;
        });
    }
}
