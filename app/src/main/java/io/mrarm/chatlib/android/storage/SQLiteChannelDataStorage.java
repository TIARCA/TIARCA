package io.mrarm.chatlib.android.storage;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.util.Date;
import java.util.concurrent.Future;

import io.mrarm.chatlib.android.storage.contract.ChannelDataContract;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.irc.ChannelDataStorage;

public class SQLiteChannelDataStorage implements ChannelDataStorage {

    private final SQLiteMiscStorage storage;

    public SQLiteChannelDataStorage(SQLiteMiscStorage storage) {
        this.storage = storage;
    }

    @Override
    public Future<StoredData> getOrCreateChannelData(String channel) {
        return storage.queue(() -> {
            SQLiteDatabase db = storage.getDatabase();
            try (Cursor cursor = db.rawQuery(
                    "SELECT " + ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC + "," +
                            ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_BY + "," +
                            ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_ON +
                            " FROM " + ChannelDataContract.ChannelEntry.TABLE_NAME +
                            " WHERE " + ChannelDataContract.ChannelEntry.COLUMN_NAME_CHANNEL
                            + "=?1",
                    new String[] { channel })) {
                if (!cursor.moveToFirst()) {
                    try (SQLiteStatement statement = db.compileStatement("INSERT INTO " +
                                ChannelDataContract.ChannelEntry.TABLE_NAME + " (" +
                                ChannelDataContract.ChannelEntry.COLUMN_NAME_CHANNEL + ")" +
                                "VALUES (?1)")) {
                        statement.bindString(1, channel);
                        statement.executeInsert();
                    }
                    return null;
                }
                int topicColumn = cursor.getColumnIndex(
                        ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC);
                int topicSetByColumn = cursor.getColumnIndex(
                        ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_BY);
                int topicSetOnColumn = cursor.getColumnIndex(
                        ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_ON);
                String topic = cursor.getString(topicColumn);
                MessageSenderInfo topicSetBy = MessageStorageHelper.deserializeSenderInfo(
                        cursor.getString(topicSetByColumn), null);
                long topicSetOn = cursor.getLong(topicSetOnColumn);
                return new StoredData(topic, topicSetBy, new Date(topicSetOn * 1000L));
            }
        });
    }

    @Override
    public Future<Void> updateTopic(String channel, String topic, MessageSenderInfo setBy,
                                    Date setOn) {
        return storage.queue(() -> {
            SQLiteDatabase db = storage.getDatabase();
            try (SQLiteStatement statement = db.compileStatement(
                        "UPDATE " + ChannelDataContract.ChannelEntry.TABLE_NAME +
                        " SET " + ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC + "=?2, " +
                        ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_BY + "=?3, " +
                        ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_ON + "=?4" +
                        " WHERE " + ChannelDataContract.ChannelEntry.COLUMN_NAME_CHANNEL + "=?1")) {
                statement.bindString(1, channel);
                if (topic != null) statement.bindString(2, topic);
                else statement.bindNull(2);
                if (setBy != null)
                    statement.bindString(3, MessageStorageHelper.serializeSenderInfo(setBy));
                else
                    statement.bindNull(3);
                if (setOn != null)
                    statement.bindLong(4, setOn.getTime() / 1000L);
                else
                    statement.bindNull(4);
                if (statement.executeUpdateDelete() == 0) {
                    android.content.ContentValues values = new android.content.ContentValues();
                    values.put(ChannelDataContract.ChannelEntry.COLUMN_NAME_CHANNEL, channel);
                    values.put(ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC, topic);
                    values.put(ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_BY,
                            setBy == null ? null : MessageStorageHelper.serializeSenderInfo(setBy));
                    if (setOn == null)
                        values.putNull(ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_ON);
                    else
                        values.put(ChannelDataContract.ChannelEntry.COLUMN_NAME_TOPIC_SET_ON,
                                setOn.getTime() / 1000L);
                    db.insertOrThrow(ChannelDataContract.ChannelEntry.TABLE_NAME, null, values);
                }
            }
            return null;
        });
    }

}
