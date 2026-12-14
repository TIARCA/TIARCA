package io.mrarm.chatlib.android.storage;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteCantOpenDatabaseException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.Date;
import java.util.List;

import io.mrarm.chatlib.android.storage.contract.MessagesContract;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;

public class SQLiteMessageStorageFile {

    private static final int AUTO_REMOVE_DELAY = 60 * 1000; // a minute
    private static final int CURRENT_DATABASE_VERSION = 4;

    private final SQLiteMessageStorageApi owner;
    private final long key;

    private int references = 0;
    private boolean removed = false;

    private final File file;
    private boolean readOnly;
    private SQLiteDatabase database;
    private boolean triedOpen = false;
    private SQLiteStatement insertMessage;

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

    /** Administrative scans must not leave one cached database per day.
     * Other active references still prevent closure. */
    void releaseAfterInventory() {
        removeReference();
        close(true);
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
                closeInsert();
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
            }
        }
    }

    // A logical stream retains the old row-ID namespace: one per public
    // target, one shared by all private owners. SQLite NOCASE matches the
    // former ASCII case-insensitive table identifiers.
    private static final String HISTORY = "tiarca_history";
    private static final String PRIVATE = "p";
    private static final String MESSAGE_COLUMNS = "sender_data,sender_uuid,date,text,type,extra";

    private static String stream(String channel, PrivateHistoryScope scope) {
        return scope == null ? "c:" + channel : PRIVATE;
    }

    private static String quote(String value) { return DatabaseUtils.sqlEscapeString(value); }

    private static String selection(String channel, PrivateHistoryScope scope) {
        String where = "stream=" + quote(stream(channel,scope));
        if (scope == null) return where;
        List<String> owners = new ArrayList<>();
        for (String owner : scope.visibleOwners) owners.add(quote(owner));
        return where + " AND private_owner IN (" + String.join(",",owners) + ")";
    }

    private boolean prepareRead() {
        if (!requestRead()) return false;
        resetLegacyMessageTables();
        return true;
    }

    private void closeInsert() {
        if (insertMessage != null) {
            insertMessage.close();
            insertMessage = null;
        }
    }

    private static void appendTypeFilter(StringBuilder query,
                                         Iterable<MessageInfo.MessageType> types, boolean exclude) {
        if (types == null) return;
        query.append(exclude ? " AND type NOT IN(" : " AND type IN(");
        boolean first = true;
        for (MessageInfo.MessageType type : types) {
            if (!first) query.append(',');
            query.append(type.asInt());
            first = false;
        }
        query.append(')');
    }

    private static MessageInfo readMessage(Cursor cursor) {
        byte[] uuid = cursor.getBlob(2);
        String sender = cursor.getString(1);
        return MessageStorageHelper.deserializeMessage(
                sender == null ? null : MessageStorageHelper.deserializeSenderInfo(
                        sender, uuid == null ? null : MessageStorageHelper.bytesToUUID(uuid)),
                new Date(cursor.getLong(3)), cursor.getString(4), cursor.getInt(5), cursor.getString(6));
    }

    private static void bindMessage(SQLiteStatement statement, MessageInfo message) {
        if (message.getSender() == null) {
            statement.bindNull(1);
            statement.bindNull(2);
        } else {
            statement.bindString(1, MessageStorageHelper.serializeSenderInfo(message.getSender()));
            if (message.getSender().getUserUUID() == null) statement.bindNull(2);
            else statement.bindBlob(2, MessageStorageHelper.uuidToBytes(message.getSender().getUserUUID()));
        }
        statement.bindLong(3, message.getDate().getTime());
        if (message.getMessage() == null) statement.bindNull(4);
        else statement.bindString(4, message.getMessage());
        statement.bindLong(5, message.getType().asInt());
        statement.bindString(6, MessageStorageHelper.serializeExtraData(message));
    }

    SQLiteMessageStorageApi.ReplyOriginal findReplyOriginal(String channel, int before,
            String ircId, boolean statusMessage) {
        return findReplyOriginal(channel,before,ircId,statusMessage,null);
    }

    SQLiteMessageStorageApi.ReplyOriginal findReplyOriginal(String channel, int before,
            String ircId, boolean statusMessage, PrivateHistoryScope scope) {
        synchronized (this) {
            if (!prepareRead()) return null;
            String query = "SELECT _id," + MESSAGE_COLUMNS + " FROM " + HISTORY
                    + " WHERE " + selection(channel,scope)
                    + " AND type IN (0,1,2) AND instr(extra,?) > 0"
                    + (before >= 0 ? " AND _id < ?" : "") + " ORDER BY _id DESC";
            String needle = MessageStorageHelper.replyLookupNeedle(ircId);
            String[] args = before >= 0
                    ? new String[]{needle, String.valueOf(before)} : new String[]{needle};
            try (Cursor cursor = database.rawQuery(query, args)) {
                while (cursor.moveToNext()) {
                    MessageInfo message = readMessage(cursor);
                    if (ircId.equals(message.getIrcMessageId()) && message.isStatusMessage() == statusMessage
                            && message.getSender() != null && message.getMessage() != null)
                        return new SQLiteMessageStorageApi.ReplyOriginal(
                                new SQLiteMessageStorageApi.MyMessageId(key, cursor.getInt(0),scope), message);
                }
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
            if (!prepareRead()) return null;
            StringBuilder query = new StringBuilder("SELECT _id,").append(MESSAGE_COLUMNS)
                    .append(" FROM ").append(HISTORY)
                    .append(" WHERE type!=").append(MessageStorageHelper.TYPE_DELETED)
                    .append(" AND ").append(selection(channel,scope));
            if (id != -1) query.append(" AND _id").append(newer ? '>' : '<').append(id);
            if (filterOptions != null) {
                appendTypeFilter(query, filterOptions.excludeMessageTypes, true);
                appendTypeFilter(query, filterOptions.restrictToMessageTypes, false);
            }
            query.append(" ORDER BY _id");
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
                    ret.add(readMessage(cursor));
                    retIds.add(new SQLiteMessageStorageApi.MyMessageId(key, cursor.getInt(0),scope));
                }
                int after = cursor.moveToLast() ? cursor.getInt(0) : -1;
                return new MessageQueryResult(ret, retIds, after);
            }
        }
    }

    public long addMessage(String channel, MessageInfo message) {
        return addMessage(channel,message,null);
    }

    public long addMessage(String channel, MessageInfo message, PrivateHistoryScope scope) {
        synchronized (this) {
            requireWrite();
            resetLegacyMessageTables();
            String stream = stream(channel,scope);
            if (insertMessage == null)
                insertMessage = database.compileStatement("INSERT INTO " + HISTORY
                        + " (" + MESSAGE_COLUMNS + ",stream,private_owner,_id)"
                        + " SELECT ?1,?2,?3,?4,?5,?6,?7,?8,coalesce(max(_id),0)+1 FROM "
                        + HISTORY + " WHERE stream=?7");
            database.beginTransaction();
            try {
                bindMessage(insertMessage,message);
                insertMessage.bindString(7,stream);
                insertMessage.bindString(8,scope==null?"":scope.owner);
                insertMessage.execute();
                long id = DatabaseUtils.longForQuery(database,
                        "SELECT max(_id) FROM " + HISTORY + " WHERE stream=?",new String[]{stream});
                if (scope!=null && (message.getType()==MessageInfo.MessageType.NORMAL
                        ||message.getType()==MessageInfo.MessageType.NOTICE
                        ||message.getType()==MessageInfo.MessageType.ME)) {
                    long at=message.getDate().getTime();
                    database.execSQL("INSERT OR IGNORE INTO tiarca_private_peers(owner,nick,at) VALUES(?,?,?)",
                            new Object[]{scope.owner,channel,at});
                    database.execSQL("UPDATE tiarca_private_peers SET nick=?,at=? WHERE owner=? AND at<=?",
                            new Object[]{channel,at,scope.owner,at});
                }
                database.setTransactionSuccessful();
                return id;
            } finally {
                insertMessage.clearBindings();
                database.endTransaction();
            }
        }
    }

    /** Update only the original, still-existing outgoing row (including its unique local id). */
    public synchronized boolean updateOutgoingMessage(String channel, long id, MessageInfo previous, MessageInfo replacement) {
        return updateOutgoingMessage(channel,id,previous,replacement,null);
    }

    public synchronized boolean updateOutgoingMessage(String channel, long id, MessageInfo previous,
            MessageInfo replacement, PrivateHistoryScope scope) {
        if (!prepareRead()) return false;
        requireWrite();
        try (SQLiteStatement statement = database.compileStatement("UPDATE " + HISTORY +
                " SET sender_data=?,sender_uuid=?,date=?,text=?,type=?,extra=? WHERE _id=? AND type!=-1 AND extra=? AND "+selection(channel,scope))) {
            bindMessage(statement,replacement);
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
        if (!prepareRead()) return;
        requireWrite();
        secureDelete();
        database.beginTransaction();
        try {
            erase(selection(channel,scope)+" AND _id>=? AND _id<=?",new String[]{
                    String.valueOf(firstId),String.valueOf(lastId)});
            if(scope!=null)
                database.execSQL("DELETE FROM tiarca_private_peers WHERE NOT EXISTS(SELECT 1 FROM "
                        +HISTORY+" h WHERE h.stream='p' AND h.private_owner=tiarca_private_peers.owner"
                        +" AND h.type IN(0,1,2))");
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        compactFreedPages();
    }

    private void secureDelete() {
        try(Cursor secure=database.rawQuery("PRAGMA secure_delete=ON",null)) {secure.moveToFirst();}
    }

    // Only the highest logical row ID in each stream is retained as a blank marker.
    // The marker is never a readable row or an owner of a private conversation.
    private void erase(String where,String[] args) {
        String high="(SELECT max(h._id) FROM "+HISTORY+" h WHERE h.stream="+HISTORY+".stream)";
        database.delete(HISTORY,where+" AND _id<>"+high,args);
        database.execSQL("UPDATE "+HISTORY+" SET sender_data=NULL,sender_uuid=NULL,date=0,"
                +"text=NULL,type=-1,extra=NULL,private_owner='' WHERE "+where,args);
        database.execSQL("DELETE FROM "+HISTORY+" WHERE type=-1 AND _id<>"+high);
    }

    synchronized boolean hasCurrentSchema() {
        return requestRead()&&database.getVersion()==CURRENT_DATABASE_VERSION;
    }

    /** Atomic in-place v3 migration; retain the old daily ID and per-stream row IDs.
     * The pre-v3 reset policy is unchanged. Unknown tables are never dropped. */
    public synchronized int resetLegacyMessageTables() {
        if (!requestRead()) return 0;
        int version=database.getVersion();
        if (version==CURRENT_DATABASE_VERSION) return 0;
        if (version>CURRENT_DATABASE_VERSION) throw new IllegalStateException("Unsupported history schema");
        requireWrite();
        secureDelete();
        closeInsert();
        database.beginTransaction();
        int discarded=0;
        try {
            database.execSQL("CREATE TABLE "+HISTORY+" (stream TEXT COLLATE NOCASE NOT NULL,"
                    +"_id INTEGER NOT NULL,sender_data TEXT,sender_uuid BLOB,date INTEGER,text TEXT,"
                    +"type INTEGER,extra TEXT,private_owner TEXT NOT NULL,PRIMARY KEY(stream,_id)) WITHOUT ROWID");
            database.execSQL("CREATE INDEX tiarca_history_private ON "+HISTORY
                    +" (private_owner,_id) WHERE stream='p' AND type<>-1");
            database.execSQL("CREATE TABLE IF NOT EXISTS tiarca_private_peers(owner TEXT PRIMARY KEY,"
                    +"nick TEXT NOT NULL,at INTEGER NOT NULL)");
            String prefix=MessagesContract.MessageEntry.TABLE_NAME_PREFIX;
            for(String table:channelTables()) {
                if(version==3)
                    migrateRows(table,quote("c:"+table.substring(prefix.length())),"''");
                else discarded++;
                database.execSQL("DROP TABLE "+quote(table));
            }
            if(tableExists("tiarca_private_history_v2")) {
                migrateRows("tiarca_private_history_v2","'p'","private_owner");
                database.execSQL("DROP TABLE tiarca_private_history_v2");
            }
            database.setVersion(CURRENT_DATABASE_VERSION);
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        compactFreedPages();
        return discarded;
    }

    private void migrateRows(String table,String stream,String owner) {
        database.execSQL("INSERT INTO "+HISTORY+" (stream,_id,"+MESSAGE_COLUMNS+",private_owner)"
                +" SELECT "+stream+",_id,"+MESSAGE_COLUMNS+","+owner+" FROM "+quote(table));
    }

    public synchronized List<PrivateHistoryEntry> privateHistoryEntries() {
        return inventory(true);
    }

    public synchronized List<PrivateHistoryEntry> channelHistoryEntries() {
        return inventory(false);
    }

    private List<PrivateHistoryEntry> inventory(boolean privateRows) {
        if(!prepareRead())throw new IllegalStateException("Unreadable chat history");
        List<PrivateHistoryEntry> rows=new ArrayList<>();
        String owner=privateRows?"h.private_owner":"substr(h.stream,3)";
        String nick=privateRows?"coalesce(p.nick,'')":owner;
        try(Cursor c=database.rawQuery("SELECT "+owner+","+nick+","
                +"coalesce(max(CASE WHEN h.type IN (0,1,2) THEN h.date END),0),"
                +"sum(CASE WHEN h.type IN (0,1,2) THEN 1 ELSE 0 END),"
                +"sum(coalesce(length(CAST(h.text AS BLOB)),0)+coalesce(length(CAST(h.sender_data AS BLOB)),0)"
                +"+coalesce(length(h.sender_uuid),0)+coalesce(length(CAST(h.extra AS BLOB)),0)"
                +"+length(h.private_owner)+24) FROM "+HISTORY+" h "
                +(privateRows?"LEFT JOIN tiarca_private_peers p ON p.owner=h.private_owner ":"")
                +"WHERE h.type<>-1 AND h.stream"+(privateRows?"='p'":"<>'p'")
                +" GROUP BY "+(privateRows?"h.private_owner":"h.stream"),null)) {
            while(c.moveToNext())rows.add(new PrivateHistoryEntry(
                    privateRows?c.getString(0):channelHistoryKey(c.getString(0)),c.getString(1),
                    c.getLong(2),c.getLong(3),c.getLong(4)));
        }
        return rows;
    }

    /** Includes orphan metadata so explicit removal can scrub it on every day. */
    synchronized List<String> privatePeerOwners() {
        if(!prepareRead())throw new IllegalStateException("Unreadable chat history");
        List<String> owners=new ArrayList<>();
        try(Cursor c=database.rawQuery("SELECT owner FROM tiarca_private_peers",null)) {
            while(c.moveToNext())owners.add(c.getString(0));
        }
        return owners;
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

    public void deleteChannelHistories(Set<String> channels) {
        deleteHistories(channels,Collections.emptySet());
    }

    public void deletePrivateOwners(Set<String> owners) {
        deleteHistories(Collections.emptySet(),owners);
    }

    /** Both namespaces use the same physical deletion, with separate scopes. */
    public synchronized void deleteHistories(Set<String> channels,Set<String> owners) {
        if(channels.isEmpty()&&owners.isEmpty())return;
        if(!prepareRead())throw new IllegalStateException("Unreadable chat history");
        requireWrite();
        secureDelete();
        database.beginTransaction();
        try {
            eraseOwners(channels,false);
            eraseOwners(owners,true);
            database.setTransactionSuccessful();
        } finally {database.endTransaction();}
        compactFreedPages();
    }

    private void eraseOwners(Set<String> owners,boolean privateRows) {
        List<String> selected=new ArrayList<>();
        for(String owner:owners)selected.add(privateRows?owner:stream(owner,null));
        for(int i=0;i<selected.size();i+=250) {
            String[] args=selected.subList(i,Math.min(i+250,selected.size())).toArray(new String[0]);
            String in=" IN ("+String.join(",",Collections.nCopies(args.length,"?"))+")";
            erase(privateRows?"stream='p' AND private_owner"+in:"stream"+in,args);
            if(privateRows)database.delete("tiarca_private_peers","owner"+in,args);
        }
    }

    /** Unknown tables fail closed rather than being unlinked. */
    public synchronized boolean isEmptyHistoryFile() {
        if(!prepareRead())throw new IllegalStateException("Unreadable chat history");
        try(Cursor c=database.rawQuery("SELECT 1 FROM "+HISTORY+" WHERE type<>-1 LIMIT 1",null)) {
            if(c.moveToFirst())return false;
        }
        try(Cursor c=database.rawQuery("SELECT name FROM sqlite_master WHERE type='table'",null)) {
            while(c.moveToNext()) {
                String name=c.getString(0);
                if(!HISTORY.equals(name)&&!"tiarca_private_peers".equals(name)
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
            closeInsert();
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
