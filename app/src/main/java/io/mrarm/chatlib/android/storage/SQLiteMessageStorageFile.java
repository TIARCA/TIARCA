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
    private static final int CURRENT_DATABASE_VERSION = 3;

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
                owner.getHandler().removeCallbacks(removeRunnable);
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
            if (database != null && readOnly) {
                database.close();
                database = null;
            }
            if (database == null) {
                readOnly = false;
                openDatabase();
                triedOpen = true;
            }
        }
    }

    private boolean requestRead() {
        synchronized (this) {
            if (triedOpen)
                return database != null;

            try {
                openDatabase();
                triedOpen = true;
                return true;
            } catch (SQLiteCantOpenDatabaseException error) {
                // A missing daily file is normal. An existing unreadable file
                // is not empty history and a transient failure must be retryable.
                triedOpen = false;
                if (file.exists()) throw error;
                return false;
            }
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
            // The very first write to an older file must not survive into the
            // namespace being reset. New writes always follow the upgrade.
            resetLegacyMessageTables();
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
            if(scope!=null) {
                database.execSQL("CREATE TABLE IF NOT EXISTS tiarca_private_peers(owner TEXT PRIMARY KEY,nick TEXT NOT NULL,at INTEGER NOT NULL)");
                if(message.getType()==MessageInfo.MessageType.NORMAL||message.getType()==MessageInfo.MessageType.NOTICE
                        ||message.getType()==MessageInfo.MessageType.ME) {
                    long at=message.getDate().getTime();
                    database.execSQL("INSERT OR IGNORE INTO tiarca_private_peers(owner,nick,at) VALUES(?,?,?)",
                            new Object[]{scope.owner,channel,at});
                    database.execSQL("UPDATE tiarca_private_peers SET nick=?,at=? WHERE owner=? AND at<=?",
                            new Object[]{channel,at,scope.owner,at});
                }
            }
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

    public synchronized void removeMessage(String channel,long id) {
        removeMessageRange(channel,id,id,null);
    }

    public synchronized void removeMessageRange(String channel,long firstId,long lastId) {
        removeMessageRange(channel,firstId,lastId,null);
    }

    public synchronized void removeMessageRange(String channel,long firstId,long lastId,PrivateHistoryScope scope) {
        requireWrite();
        String name=scope==null?MessagesContract.MessageEntry.TABLE_NAME_PREFIX+channel:"tiarca_private_history_v2";
        if(!tableExists(name))return;
        String table=historyTable(channel,scope);
        try(Cursor secure=database.rawQuery("PRAGMA secure_delete=ON",null)) {secure.moveToFirst();}
        database.beginTransaction();
        try {
            database.execSQL("UPDATE "+table+" SET sender_data=NULL,sender_uuid=NULL,date=0,text=NULL,type=-1,extra=NULL"
                    +(scope==null?"":",private_owner=''")
                    +" WHERE _id>=? AND _id<=? AND type<>-1"+ownerFilter(scope),
                    new Object[]{firstId,lastId});
            database.execSQL("DELETE FROM "+table+" WHERE type=-1 AND _id<>(SELECT max(_id) FROM "+table+")");
            if(scope!=null&&tableExists("tiarca_private_peers"))
                database.execSQL("DELETE FROM tiarca_private_peers WHERE NOT EXISTS(SELECT 1 FROM tiarca_private_history_v2 h"
                        +" WHERE h.private_owner=tiarca_private_peers.owner AND h.type IN(0,1,2))");
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        compactFreedPages();
    }

    synchronized boolean hasCurrentSchema() {
        return requestRead()&&database.getVersion()>=CURRENT_DATABASE_VERSION;
    }

    /** One-time reset of all legacy nickname/channel message tables.
     * The new identity-owned PVT table has a different namespace. */
    public synchronized int resetLegacyMessageTables() {
        if(!requestRead()||database.getVersion()>=CURRENT_DATABASE_VERSION)return 0;
        List<String> obsolete=new ArrayList<>();
        String prefix=MessagesContract.MessageEntry.TABLE_NAME_PREFIX;
        try(Cursor c=database.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)) {
            while(c.moveToNext()) {
                String name=c.getString(0);
                if(name.regionMatches(true,0,prefix,0,prefix.length()))obsolete.add(name);
            }
        }
        requireWrite();
        try(Cursor secure=database.rawQuery("PRAGMA secure_delete=ON",null)) {secure.moveToFirst();}
        for(SQLiteStatement statement:createMessageStatements.values())statement.close();
        createMessageStatements.clear();
        database.beginTransaction();
        try {
            for(String name:obsolete)
                database.execSQL("DROP TABLE "+android.database.DatabaseUtils.sqlEscapeString(name));
            database.setVersion(CURRENT_DATABASE_VERSION);
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        if(!obsolete.isEmpty())compactFreedPages();
        return obsolete.size();
    }

    /** Count real messages separately from presence events. Byte count is a logical estimate. */
    public synchronized List<PrivateHistoryEntry> privateHistoryEntries() {
        List<PrivateHistoryEntry> rows=new ArrayList<>();
        if(!requestRead())throw new IllegalStateException("Unreadable chat history");
        if(!tableExists("tiarca_private_history_v2"))return rows;
        boolean peers=tableExists("tiarca_private_peers");
        String nick=peers?"coalesce(p.nick,'')":"''";
        try(Cursor c=database.rawQuery("SELECT h.private_owner,"+nick+","
                +"coalesce(max(CASE WHEN h.type IN (0,1,2) THEN h.date END),0),"
                +"sum(CASE WHEN h.type IN (0,1,2) THEN 1 ELSE 0 END),"
                +"sum(coalesce(length(CAST(h.text AS BLOB)),0)+coalesce(length(CAST(h.sender_data AS BLOB)),0)"
                +"+coalesce(length(h.sender_uuid),0)+coalesce(length(CAST(h.extra AS BLOB)),0)+length(h.private_owner)+24)"
                +" FROM tiarca_private_history_v2 h "
                +(peers?"LEFT JOIN tiarca_private_peers p ON p.owner=h.private_owner ":"")
                +"WHERE h.type<>-1 GROUP BY h.private_owner",null)) {
            while(c.moveToNext())rows.add(new PrivateHistoryEntry(c.getString(0),c.getString(1),
                    c.getLong(2),c.getLong(3),c.getLong(4)));
        }
        return rows;
    }

    // SQLite table identifiers compare ASCII case-insensitively. Do not fold
    // Unicode or RFC1459 punctuation here: the actual table is authoritative.
    public static String channelHistoryKey(String channel) {
        if(channel==null)return "null";
        StringBuilder key=new StringBuilder(channel.length());
        for(int i=0;i<channel.length();i++) {
            char ch=channel.charAt(i);
            key.append(ch>='A'&&ch<='Z'?(char)(ch+('a'-'A')):ch);
        }
        return key.toString();
    }

    private List<String> channelTables() {
        List<String> result=new ArrayList<>();
        String prefix=MessagesContract.MessageEntry.TABLE_NAME_PREFIX;
        try(Cursor c=database.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)) {
            while(c.moveToNext()) {
                String name=c.getString(0);
                if(name.regionMatches(true,0,prefix,0,prefix.length()))result.add(name);
            }
        }
        return result;
    }

    /** The v3 reset removed every legacy nickname table; subsequent writes
     * route PVTs to the separate owner table. The other tables are the public
     * and server-console histories, including nonstandard IRC channel types. */
    public synchronized List<PrivateHistoryEntry> channelHistoryEntries() {
        List<PrivateHistoryEntry> result=new ArrayList<>();
        if(!requestRead())throw new IllegalStateException("Unreadable chat history");
        resetLegacyMessageTables();
        int prefix=MessagesContract.MessageEntry.TABLE_NAME_PREFIX.length();
        for(String table:channelTables()) {
            String name=table.substring(prefix),key=channelHistoryKey(name);
            try(Cursor c=database.rawQuery("SELECT count(*),coalesce(max(CASE WHEN type IN (0,1,2) THEN date END),0),"
                    +"sum(CASE WHEN type IN (0,1,2) THEN 1 ELSE 0 END),"
                    +"sum(coalesce(length(CAST(text AS BLOB)),0)+coalesce(length(CAST(sender_data AS BLOB)),0)"
                    +"+coalesce(length(sender_uuid),0)+coalesce(length(CAST(extra AS BLOB)),0)+24)"
                    +" FROM "+android.database.DatabaseUtils.sqlEscapeString(table)+" WHERE type<>-1",null)) {
                if(c.moveToFirst()&&c.getLong(0)>0)
                    result.add(new PrivateHistoryEntry(key,name,c.getLong(1),c.getLong(2),c.getLong(3)));
            }
        }
        return result;
    }

    /** Preserve high-water row IDs in the current file, just as PVT deletion
     * does. Never delete or rename a table from the private owner namespace. */
    public synchronized void deleteChannelHistories(java.util.Set<String> channels) {
        if(channels.isEmpty()||!requestRead())return;
        resetLegacyMessageTables();
        List<String> tables=new ArrayList<>();
        int prefix=MessagesContract.MessageEntry.TABLE_NAME_PREFIX.length();
        for(String table:channelTables())
            if(channels.contains(channelHistoryKey(table.substring(prefix))))tables.add(table);
        if(tables.isEmpty())return;
        requireWrite();
        try(Cursor secure=database.rawQuery("PRAGMA secure_delete=ON",null)) {secure.moveToFirst();}
        database.beginTransaction();
        try {
            for(String name:tables) {
                String table=android.database.DatabaseUtils.sqlEscapeString(name);
                database.execSQL("UPDATE "+table+" SET sender_data=NULL,sender_uuid=NULL,date=0,text=NULL,type=-1,extra=NULL"
                        +" WHERE _id=(SELECT max(_id) FROM "+table+")");
                database.execSQL("DELETE FROM "+table+" WHERE _id<>(SELECT max(_id) FROM "+table+")");
            }
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        compactFreedPages();
    }

    /** Physical deletion, never a nickname-table operation. Keep row IDs monotonic by
     * retaining a deleted high-water row without its contents if required. */
    public synchronized void deletePrivateOwners(java.util.Set<String> owners) {
        if(owners.isEmpty()||!requestRead()||!tableExists("tiarca_private_history_v2"))return;
        requireWrite();
        try(Cursor secure=database.rawQuery("PRAGMA secure_delete=ON",null)) { secure.moveToFirst(); }
        database.beginTransaction();
        try {
            for(String owner:owners) {
                database.execSQL("UPDATE tiarca_private_history_v2 SET sender_data=NULL,sender_uuid=NULL,date=0,"
                        +"text=NULL,type=-1,extra=NULL,private_owner='' WHERE private_owner=? "
                        +"AND _id=(SELECT max(_id) FROM tiarca_private_history_v2)",new Object[]{owner});
                database.delete("tiarca_private_history_v2","private_owner=?",new String[]{owner});
                if(tableExists("tiarca_private_peers"))
                    database.delete("tiarca_private_peers","owner=?",new String[]{owner});
            }
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        compactFreedPages();
    }

    /** A dated DB containing only deleted high-water markers is empty.
     * Unknown tables fail closed rather than being unlinked. */
    public synchronized boolean isEmptyHistoryFile() {
        if(!requestRead())throw new IllegalStateException("Unreadable chat history");
        resetLegacyMessageTables();
        List<String> tables=channelTables();
        if(tableExists("tiarca_private_history_v2"))tables.add("tiarca_private_history_v2");
        for(String table:tables) {
            try(Cursor c=database.rawQuery("SELECT 1 FROM "+android.database.DatabaseUtils.sqlEscapeString(table)
                    +" WHERE type<>-1 LIMIT 1",null)) {if(c.moveToFirst())return false;}
        }
        try(Cursor c=database.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)) {
            while(c.moveToNext()) {
                String name=c.getString(0);
                if(!tables.contains(name)&&!"tiarca_private_peers".equals(name)
                        &&!"android_metadata".equals(name)&&!"sqlite_sequence".equals(name))return false;
            }
        }
        return true;
    }

    public synchronized long occupiedBytes() {
        if(!requestRead())throw new IllegalStateException("Unreadable chat history");
        return SQLiteCompactionPolicy.occupiedBytes(database);
    }

    synchronized void compactFreedPages() {
        // Compact on the serialized storage worker, not on the IRC/UI thread.
        try {
            if(!requestRead()||!SQLiteCompactionPolicy.shouldCompact(database))return;
            requireWrite();
            for(SQLiteStatement statement:createMessageStatements.values())statement.close();
            createMessageStatements.clear();
            database.execSQL("VACUUM");
        } catch(SQLiteException e) {
            android.util.Log.w("PrivateHistory","Compaction deferred; freed pages remain reusable",e);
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

}
