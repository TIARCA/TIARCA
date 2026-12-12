package io.mrarm.chatlib.android.storage;

import android.database.Cursor;
import android.database.sqlite.SQLiteCantOpenDatabaseException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.mrarm.chatlib.android.storage.contract.MessagesContract;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;

public class SQLiteMessageStorageFile {

    private static final int AUTO_REMOVE_DELAY = 60 * 1000; // a minute
    private static final int CURRENT_DATABASE_VERSION = 1;

    private final SQLiteMessageStorageApi owner;
    private final long key;

    private int references = 0;
    private boolean removed = false;

    private final File file;
    private boolean readOnly;
    private SQLiteDatabase database;
    private boolean triedOpen = false;
    private final Map<String, SQLiteStatement> createMessageStatements = new HashMap<>();

    private Runnable removeRunnable = () -> close(true);

    public SQLiteMessageStorageFile(SQLiteMessageStorageApi owner, long key, File file,
                                    boolean readOnly) {
        this.owner = owner;
        this.key = key;
        this.file = file;
        this.readOnly = readOnly;
    }

    public boolean addReference() {
        synchronized (this) {
            if (removed)
                return false;
            if (references == 0)
                owner.getHandler().removeCallbacks(removeRunnable);
            references++;
        }
        return true;
    }

    public void removeReference() {
        synchronized (this) {
            references--;
            if (references == 0)
                owner.getHandler().postDelayed(removeRunnable, AUTO_REMOVE_DELAY);
        }
    }

    void close(boolean deleteFromOwner) {
        // openFileFor() always locks owner.files before calling addReference(), which
        // locks this file. The upstream implementation used the opposite order here
        // (file -> owner.files), allowing a permanent deadlock between the main
        // Handler and the storage executor. Keep one global lock order everywhere.
        synchronized (owner.files) {
            synchronized (this) {
                // A delayed auto-close may already be queued when a new reference is
                // acquired. In that case the file must remain open.
                if (deleteFromOwner && references != 0)
                    return;
                removed = true;
                for (SQLiteStatement statement : createMessageStatements.values())
                    statement.close();
                createMessageStatements.clear();
                if (database != null) {
                    database.close();
                    database = null;
                }
                if (deleteFromOwner) {
                    if (owner.files.get(key) == SQLiteMessageStorageFile.this)
                        owner.files.remove(key);
                }
            }
        }
    }

    public void requireWrite() {
        synchronized (this) {
            triedOpen = true;
            if (database == null) {
                readOnly = false;
                openDatabase();
            } else if (readOnly) {
                database.close();
                readOnly = false;
                openDatabase();
            }
        }
    }

    private boolean requestRead() {
        synchronized (this) {
            if (triedOpen)
                return database != null;

            triedOpen = true;
            try {
                openDatabase();
            } catch (SQLiteCantOpenDatabaseException e) {
                e.printStackTrace();
                return false;
            }
            return true;
        }
    }

    private void openDatabase() {
        synchronized (this) {
            if (readOnly) {
                database = SQLiteDatabase.openDatabase(file.toString(), null, SQLiteDatabase.OPEN_READONLY);
            } else {
                database = SQLiteDatabase.openOrCreateDatabase(file, null);
                if (database.getVersion() == 0) {
                    createDatabaseTables();
                    database.setVersion(CURRENT_DATABASE_VERSION);
                }
            }
        }
    }

    private void createDatabaseTables() {
        //
    }

    // One daily PVT table gives related histories a common row-ID space.
    // Channel tables and their existing identifiers remain unchanged.
    private static final String PRIVATE_TABLE = "'tiarca_private_history_v2'";
    private static final String OWNER_COLUMN = "private_owner";
    private static String historyTable(String channel, PrivateHistoryScope scope) {
        return scope == null ? MessagesContract.MessageEntry.getEscapedTableName(channel) : PRIVATE_TABLE;
    }
    private static String ownerFilter(PrivateHistoryScope scope) {
        if(scope==null)return "";
        StringBuilder sql=new StringBuilder(" AND "+OWNER_COLUMN+" IN (");
        boolean first=true;
        for(String owner:scope.visibleOwners) {
            if(!first)sql.append(',');
            sql.append(android.database.DatabaseUtils.sqlEscapeString(owner));
            first=false;
        }
        return sql.append(')').toString();
    }

    private boolean appendWhereOrAnd(StringBuilder query, boolean hasAppendedWhere) {
        if (hasAppendedWhere)
            query.append(" AND ");
        else
            query.append(" WHERE ");
        return true;
    }

    private void appendFilterQuery(StringBuilder query, MessageFilterOptions options,
                                   boolean hasAppendedWhere) {
        if (options.excludeMessageTypes != null) {
            hasAppendedWhere = appendWhereOrAnd(query, hasAppendedWhere);
            query.append(MessagesContract.MessageEntry.COLUMN_NAME_TYPE + " NOT IN(");
            boolean f = true;
            for (MessageInfo.MessageType type : options.excludeMessageTypes) {
                if (!f)
                    query.append(',');
                query.append(type.asInt());
                f = false;
            }
            query.append(")");
        }
        if (options.restrictToMessageTypes != null) {
            hasAppendedWhere = appendWhereOrAnd(query, hasAppendedWhere);
            query.append(MessagesContract.MessageEntry.COLUMN_NAME_TYPE + " IN(");
            boolean f = true;
            for (MessageInfo.MessageType type : options.restrictToMessageTypes) {
                if (!f)
                    query.append(',');
                query.append(type.asInt());
                f = false;
            }
            query.append(")");
        }
    }

    SQLiteMessageStorageApi.ReplyOriginal findReplyOriginal(String channel, int before,
            String ircId, boolean statusMessage) {
        return findReplyOriginal(channel,before,ircId,statusMessage,null);
    }

    SQLiteMessageStorageApi.ReplyOriginal findReplyOriginal(String channel, int before,
            String ircId, boolean statusMessage, PrivateHistoryScope scope) {
        synchronized (this) {
            if (!requestRead())
                return null;
            String query = "SELECT _id,sender_data,sender_uuid,date,text,type,extra FROM "
                    + historyTable(channel,scope)
                    + " WHERE type IN (0,1,2) AND instr(extra,?) > 0" + ownerFilter(scope)
                    + (before >= 0 ? " AND _id < ?" : "") + " ORDER BY _id DESC";
            String needle = MessageStorageHelper.replyLookupNeedle(ircId);
            String[] args = before >= 0
                    ? new String[]{needle, String.valueOf(before)} : new String[]{needle};
            try (Cursor cursor = database.rawQuery(query, args)) {
                while (cursor.moveToNext()) {
                    byte[] uuid = cursor.getBlob(2);
                    MessageInfo message = MessageStorageHelper.deserializeMessage(
                            cursor.getString(1) == null ? null : MessageStorageHelper.deserializeSenderInfo(
                                    cursor.getString(1), uuid == null ? null : MessageStorageHelper.bytesToUUID(uuid)),
                            new Date(cursor.getLong(3)), cursor.getString(4),
                            cursor.getInt(5), cursor.getString(6));
                    if (ircId.equals(message.getIrcMessageId()) && message.isStatusMessage() == statusMessage
                            && message.getSender() != null && message.getMessage() != null)
                        return new SQLiteMessageStorageApi.ReplyOriginal(
                                new SQLiteMessageStorageApi.MyMessageId(key, cursor.getInt(0),scope), message);
                }
            } catch (SQLiteException ignored) {
                // Older history may have no table for this conversation.
            }
            return null;
        }
    }

    public MessageQueryResult getMessages(String channel, int id, int offset, int limit,
                                          boolean newer,
                                          MessageFilterOptions filterOptions) {
        return getMessages(channel,id,offset,limit,newer,filterOptions,null);
    }

    public MessageQueryResult getMessages(String channel, int id, int offset, int limit,
                                          boolean newer, MessageFilterOptions filterOptions,
                                          PrivateHistoryScope scope) {
        synchronized (this) {
            if (!requestRead())
                return null;

            String tableName = historyTable(channel,scope);
            StringBuilder query = new StringBuilder();
            query.append("SELECT " +
                    MessagesContract.MessageEntry._ID + "," +
                    MessagesContract.MessageEntry.COLUMN_NAME_SENDER_DATA + "," +
                    MessagesContract.MessageEntry.COLUMN_NAME_SENDER_UUID + "," +
                    MessagesContract.MessageEntry.COLUMN_NAME_DATE + "," +
                    MessagesContract.MessageEntry.COLUMN_NAME_TEXT + "," +
                    MessagesContract.MessageEntry.COLUMN_NAME_TYPE + "," +
                    MessagesContract.MessageEntry.COLUMN_NAME_EXTRA_DATA +
                    " FROM ");
            query.append(tableName);
            query.append(" WHERE " + MessagesContract.MessageEntry.COLUMN_NAME_TYPE + "!=" +
                    MessageStorageHelper.TYPE_DELETED);
            query.append(ownerFilter(scope));
            if (id != -1) {
                query.append(" AND " + MessagesContract.MessageEntry._ID);
                query.append(newer ? '>' : '<');
                query.append(id);
            }
            if (filterOptions != null) {
                appendFilterQuery(query, filterOptions, true);
            }
            query.append(" ORDER BY " + MessagesContract.MessageEntry._ID);
            query.append(newer ? " ASC" : " DESC");
            query.append(" LIMIT ");
            query.append(limit);
            if (offset != 0) {
                query.append(" OFFSET ");
                query.append(offset);
            }
            try (Cursor cursor = database.rawQuery(query.toString(), null)) {
                List<MessageInfo> ret = new ArrayList<>(cursor.getCount());
                List<MessageId> retIds = new ArrayList<>(cursor.getCount());
                if (!newer) {
                    cursor.moveToLast();
                    cursor.moveToNext();
                }
                while (newer ? cursor.moveToNext() : cursor.moveToPrevious()) {
                    byte[] uuidBlob = cursor.getBlob(2);
                    ret.add(MessageStorageHelper.deserializeMessage(
                            cursor.getString(1) != null ? MessageStorageHelper.deserializeSenderInfo(cursor.getString(1), uuidBlob != null ? MessageStorageHelper.bytesToUUID(uuidBlob) : null) : null,
                            new Date(cursor.getLong(3)),
                            cursor.getString(4),
                            cursor.getInt(5),
                            cursor.getString(6)
                    ));
                    retIds.add(new SQLiteMessageStorageApi.MyMessageId(key, cursor.getInt(0),scope));
                }
                int after = cursor.moveToLast() ? cursor.getInt(0) : -1;
                return new MessageQueryResult(ret, retIds, after);
            } catch (SQLiteException e) {
                return null;
            }
        }
    }

    public long addMessage(String channel, MessageInfo message) {
        return addMessage(channel,message,null);
    }

    public long addMessage(String channel, MessageInfo message, PrivateHistoryScope scope) {
        synchronized (this) {
            requireWrite();
            String tableName = historyTable(channel,scope);
            SQLiteStatement statement = createMessageStatements.get(tableName);
            if (statement == null) {
                database.execSQL(
                        "CREATE TABLE IF NOT EXISTS " + tableName + " (" +
                                MessagesContract.MessageEntry._ID + " INTEGER PRIMARY KEY," +
                                MessagesContract.MessageEntry.COLUMN_NAME_SENDER_DATA + " TEXT," +
                                MessagesContract.MessageEntry.COLUMN_NAME_SENDER_UUID + " BLOB," +
                                MessagesContract.MessageEntry.COLUMN_NAME_DATE + " INTEGER," +
                                MessagesContract.MessageEntry.COLUMN_NAME_TEXT + " TEXT," +
                                MessagesContract.MessageEntry.COLUMN_NAME_TYPE + " INTEGER," +
                                MessagesContract.MessageEntry.COLUMN_NAME_EXTRA_DATA + " TEXT" +
                                (scope==null?"":","+OWNER_COLUMN+" TEXT NOT NULL") + ")");
                if(scope!=null)database.execSQL("CREATE INDEX IF NOT EXISTS tiarca_private_history_owner ON "
                        +PRIVATE_TABLE+" ("+OWNER_COLUMN+",_id)");
                statement = database.compileStatement(
                        "INSERT INTO " + tableName + " (" +
                                MessagesContract.MessageEntry.COLUMN_NAME_SENDER_DATA + "," +
                                MessagesContract.MessageEntry.COLUMN_NAME_SENDER_UUID + "," +
                                MessagesContract.MessageEntry.COLUMN_NAME_DATE + "," +
                                MessagesContract.MessageEntry.COLUMN_NAME_TEXT + "," +
                                MessagesContract.MessageEntry.COLUMN_NAME_TYPE + "," +
                                MessagesContract.MessageEntry.COLUMN_NAME_EXTRA_DATA +
                                (scope==null?"":","+OWNER_COLUMN) +
                                ") VALUES (?1,?2,?3,?4,?5,?6"+(scope==null?"":",?7")+")");
                createMessageStatements.put(tableName, statement);
            }
            if (message.getSender() != null) {
                statement.bindString(1, MessageStorageHelper.serializeSenderInfo(message.getSender()));
                if (message.getSender().getUserUUID() != null)
                    statement.bindBlob(2, MessageStorageHelper.uuidToBytes(message.getSender().getUserUUID()));
                else
                    statement.bindNull(2);
            } else {
                statement.bindNull(1);
                statement.bindNull(2);
            }
            statement.bindLong(3, message.getDate().getTime());
            if (message.getMessage() == null)
                statement.bindNull(4);
            else
                statement.bindString(4, message.getMessage());
            statement.bindLong(5, message.getType().asInt());
            statement.bindString(6, MessageStorageHelper.serializeExtraData(message));
            if(scope!=null)statement.bindString(7,scope.owner);
            long ret = statement.executeInsert();
            statement.clearBindings();
            return ret;
        }
    }

    /** Update only the original, still-existing outgoing row (including its unique local id). */
    public synchronized boolean updateOutgoingMessage(String channel, long id, MessageInfo previous, MessageInfo replacement) {
        return updateOutgoingMessage(channel,id,previous,replacement,null);
    }

    public synchronized boolean updateOutgoingMessage(String channel, long id, MessageInfo previous,
            MessageInfo replacement, PrivateHistoryScope scope) {
        requireWrite();
        if (!tableExists(scope==null?MessagesContract.MessageEntry.TABLE_NAME_PREFIX + channel:"tiarca_private_history_v2")) return false;
        String table = historyTable(channel,scope);
        try (SQLiteStatement statement = database.compileStatement("UPDATE " + table +
                " SET sender_data=?,sender_uuid=?,date=?,text=?,type=?,extra=? WHERE _id=? AND type!=-1 AND extra=?"+ownerFilter(scope))) {
            if (replacement.getSender() != null) {
                statement.bindString(1, MessageStorageHelper.serializeSenderInfo(replacement.getSender()));
                if (replacement.getSender().getUserUUID() != null)
                    statement.bindBlob(2, MessageStorageHelper.uuidToBytes(replacement.getSender().getUserUUID()));
                else statement.bindNull(2);
            } else { statement.bindNull(1); statement.bindNull(2); }
            statement.bindLong(3, replacement.getDate().getTime());
            if (replacement.getMessage() == null) statement.bindNull(4);
            else statement.bindString(4, replacement.getMessage());
            statement.bindLong(5, replacement.getType().asInt());
            statement.bindString(6, MessageStorageHelper.serializeExtraData(replacement));
            statement.bindLong(7, id);
            statement.bindString(8, MessageStorageHelper.serializeExtraData(previous));
            return statement.executeUpdateDelete() == 1;
        }
    }

    public synchronized void removeMessage(String channel, long id) {
        requireWrite();
        String tableName = MessagesContract.MessageEntry.getEscapedTableName(channel);
        database.execSQL("UPDATE " + tableName + " SET " +
                MessagesContract.MessageEntry.COLUMN_NAME_TYPE + "=" +
                    MessageStorageHelper.TYPE_DELETED +
                " WHERE " +
                MessagesContract.MessageEntry._ID + "=?", new String[]{String.valueOf(id)});
    }

    public synchronized void removeMessageRange(String channel, long firstId, long lastId) {
        removeMessageRange(channel,firstId,lastId,null);
    }

    public synchronized void removeMessageRange(String channel, long firstId, long lastId,
                                                PrivateHistoryScope scope) {
        requireWrite();
        String tableName = historyTable(channel,scope);
        database.execSQL("UPDATE " + tableName + " SET " +
                MessagesContract.MessageEntry.COLUMN_NAME_TYPE + "=" +
                    MessageStorageHelper.TYPE_DELETED +
                " WHERE " +
                MessagesContract.MessageEntry._ID + ">=? AND " +
                MessagesContract.MessageEntry._ID + "<=?" + ownerFilter(scope),
                new String[]{String.valueOf(firstId), String.valueOf(lastId)});
    }

    /** Fail closed on an unreadable history file. An existing destination
     * table, even an empty one, is treated as a separate history. */
    public synchronized boolean hasChannelHistoryTable(String channel) {
        if(!requestRead())throw new IllegalStateException("Unreadable chat history");
        return tableExists(MessagesContract.MessageEntry.TABLE_NAME_PREFIX+channel);
    }

    /** Move only an unused nickname's table; never rebuild, merge or remap rows. */
    public synchronized boolean renameChannelWithoutMerge(String oldChannel,String newChannel) {
        if(oldChannel==null||newChannel==null||oldChannel.equalsIgnoreCase(newChannel))
            throw new IllegalArgumentException("Invalid private history rename");
        if(hasChannelHistoryTable(newChannel))throw new IllegalStateException("Destination history exists");
        if(!hasChannelHistoryTable(oldChannel))return false;
        requireWrite();
        String oldTable=MessagesContract.MessageEntry.getEscapedTableName(oldChannel);
        String newTable=MessagesContract.MessageEntry.getEscapedTableName(newChannel);
        closeCreateStatement(oldTable);
        closeCreateStatement(newTable);
        database.execSQL("ALTER TABLE "+oldTable+" RENAME TO "+newTable);
        return true;
    }

    /** Moves a query table, merging it safely if the destination already exists. */
    public synchronized void renameChannel(String oldChannel, String newChannel) {
        if (oldChannel == null || newChannel == null || oldChannel.equalsIgnoreCase(newChannel))
            return;
        requireWrite();
        String oldTable = MessagesContract.MessageEntry.getEscapedTableName(oldChannel);
        String newTable = MessagesContract.MessageEntry.getEscapedTableName(newChannel);
        if (!tableExists(MessagesContract.MessageEntry.TABLE_NAME_PREFIX + oldChannel))
            return;
        closeCreateStatement(oldTable);
        closeCreateStatement(newTable);
        if (!tableExists(MessagesContract.MessageEntry.TABLE_NAME_PREFIX + newChannel)) {
            database.execSQL("ALTER TABLE " + oldTable + " RENAME TO " + newTable);
            return;
        }
        String columns = MessagesContract.MessageEntry.COLUMN_NAME_SENDER_DATA + "," +
                MessagesContract.MessageEntry.COLUMN_NAME_SENDER_UUID + "," +
                MessagesContract.MessageEntry.COLUMN_NAME_DATE + "," +
                MessagesContract.MessageEntry.COLUMN_NAME_TEXT + "," +
                MessagesContract.MessageEntry.COLUMN_NAME_TYPE + "," +
                MessagesContract.MessageEntry.COLUMN_NAME_EXTRA_DATA;
        // Incoming messages can already have created the new-nick table before the
        // asynchronous NICK history migration runs. Appending the old table to it
        // makes older messages receive the highest row IDs, hiding newer messages
        // from the latest-message page (which is paginated by row ID).
        //
        // Rebuild both tables in timestamp order, atomically. New row IDs are
        // intentional: the merged conversation must have a single ordered ID space.
        String mergedTable = MessagesContract.MessageEntry.getEscapedTableName(
                "__tiarca_nick_merge_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        String rowId = MessagesContract.MessageEntry._ID;
        String timestamp = MessagesContract.MessageEntry.COLUMN_NAME_DATE;
        database.beginTransaction();
        try {
            database.execSQL("CREATE TABLE " + mergedTable + " (" +
                    rowId + " INTEGER PRIMARY KEY," +
                    MessagesContract.MessageEntry.COLUMN_NAME_SENDER_DATA + " TEXT," +
                    MessagesContract.MessageEntry.COLUMN_NAME_SENDER_UUID + " BLOB," +
                    timestamp + " INTEGER," +
                    MessagesContract.MessageEntry.COLUMN_NAME_TEXT + " TEXT," +
                    MessagesContract.MessageEntry.COLUMN_NAME_TYPE + " INTEGER," +
                    MessagesContract.MessageEntry.COLUMN_NAME_EXTRA_DATA + " TEXT)");
            database.execSQL("INSERT INTO " + mergedTable + " (" + columns + ") SELECT " +
                    columns + " FROM (SELECT " + columns + ", 0 AS source_order, " +
                    rowId + " AS source_id FROM " + oldTable + " UNION ALL SELECT " +
                    columns + ", 1 AS source_order, " + rowId + " AS source_id FROM " +
                    newTable + ") ORDER BY " + timestamp + ", source_order, source_id");
            database.execSQL("DROP TABLE " + oldTable);
            database.execSQL("DROP TABLE " + newTable);
            database.execSQL("ALTER TABLE " + mergedTable + " RENAME TO " + newTable);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    private boolean tableExists(String name) {
        // SQLite identifiers are case-insensitive, but sqlite_master.name is not.
        // NICK spelling may differ from the original query table capitalization.
        try (Cursor cursor = database.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=? COLLATE NOCASE LIMIT 1",
                new String[] { name })) {
            return cursor.moveToFirst();
        }
    }

    private void closeCreateStatement(String escapedTableName) {
        // Prepared INSERT statements must also be invalidated when the old table
        // was created under different nickname capitalization.
        for (java.util.Iterator<Map.Entry<String, SQLiteStatement>> iterator =
                createMessageStatements.entrySet().iterator(); iterator.hasNext(); ) {
            Map.Entry<String, SQLiteStatement> entry = iterator.next();
            if (entry.getKey().equalsIgnoreCase(escapedTableName)) {
                entry.getValue().close();
                iterator.remove();
            }
        }
    }

}
