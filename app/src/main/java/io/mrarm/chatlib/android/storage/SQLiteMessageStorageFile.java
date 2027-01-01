package io.mrarm.chatlib.android.storage;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;
import java.io.File;
import java.util.*;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;

/** One indexed history database per configured server. Day and stream are
 * logical partitions, not files. Existing compact message IDs remain valid. */
public final class SQLiteMessageStorageFile {
    public static final class SnapshotValidationException extends java.io.IOException {
        private final String reasonCode;
        SnapshotValidationException(String reasonCode,String message){super(message);this.reasonCode=reasonCode;}
        SnapshotValidationException(String reasonCode,String message,Throwable cause){super(message,cause);this.reasonCode=reasonCode;}
        public String reasonCode(){return reasonCode;}
    }
    static final String FILE_NAME="messages-history.db";
    private static final String HISTORY="tiarca_history", COLUMNS="sender_data,sender_uuid,date,text,type,extra";
    private static final int VERSION=5;
    private final File file;
    private SQLiteDatabase db;
    private SQLiteStatement insert,nextId,peerUpdate,peerInsert;
    private void closeStatements(){
        if(insert!=null){insert.close();insert=null;}
        if(nextId!=null){nextId.close();nextId=null;}
        if(peerUpdate!=null){peerUpdate.close();peerUpdate=null;}
        if(peerInsert!=null){peerInsert.close();peerInsert=null;}
    }
    private long opened;

    SQLiteMessageStorageFile(File file) {this.file=file;}
    synchronized long openCount() {return opened;}

    private void open() {
        if(db!=null)return;
        SQLiteDatabase candidate=SQLiteDatabase.openOrCreateDatabase(file,null);
        try {
            int version=candidate.getVersion();
            if(version!=0&&version!=VERSION)throw new IllegalStateException("Unsupported unified history schema");
            if(version==0) {
                candidate.beginTransaction();
                try {
                    // Another offline handle may have initialized while this one waited.
                    if(candidate.getVersion()==0) {
                    candidate.execSQL("CREATE TABLE tiarca_history (stream TEXT COLLATE NOCASE NOT NULL,"
                            +"day INTEGER NOT NULL,_id INTEGER NOT NULL,sender_data TEXT,sender_uuid BLOB,"
                            +"date INTEGER,text TEXT,type INTEGER,extra TEXT,private_owner TEXT NOT NULL,"
                            +"PRIMARY KEY(stream,day,_id)) WITHOUT ROWID");
                    candidate.execSQL("CREATE INDEX tiarca_history_private ON tiarca_history(private_owner,day,_id)"
                            +" WHERE stream='p' AND type<>-1");
                    candidate.execSQL("CREATE TABLE tiarca_private_peers(day INTEGER NOT NULL,owner TEXT NOT NULL,"
                            +"nick TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(day,owner)) WITHOUT ROWID");
                    candidate.execSQL("CREATE TABLE history_imports(day INTEGER PRIMARY KEY,fingerprint TEXT NOT NULL)");
                    candidate.setVersion(VERSION);
                    }
                    if(candidate.getVersion()!=VERSION)throw new IllegalStateException("Unsupported unified history schema");
                    candidate.setTransactionSuccessful();
                } finally {candidate.endTransaction();}
            }
            db=candidate;opened++;
        } catch(RuntimeException failure) {candidate.close();throw failure;}
    }

    synchronized void close() {
        closeStatements();
        if(db!=null){db.close();db=null;}
    }

    synchronized void snapshotStreams(File destination,boolean privateStream,boolean publicStream)
            throws java.io.IOException {
        if(!privateStream&&!publicStream)throw new java.io.IOException("No history stream selected");
        open();
        if(db.inTransaction())throw new java.io.IOException("History transaction is active");
        if(db.isWriteAheadLoggingEnabled())try(Cursor c=db.rawQuery("PRAGMA wal_checkpoint(FULL)",null)) {
            if(!c.moveToFirst()||c.getInt(0)!=0||c.getInt(1)!=c.getInt(2))
                throw new java.io.IOException("History checkpoint is incomplete");
        }
        if(destination.exists()&&!destination.delete())throw new java.io.IOException("Cannot replace staged history");
        SQLiteDatabase staged=null;
        try {
            staged=SQLiteDatabase.openOrCreateDatabase(destination,null);
            staged.execSQL("CREATE TABLE tiarca_history (stream TEXT COLLATE NOCASE NOT NULL,day INTEGER NOT NULL,_id INTEGER NOT NULL,sender_data TEXT,sender_uuid BLOB,date INTEGER,text TEXT,type INTEGER,extra TEXT,private_owner TEXT NOT NULL,PRIMARY KEY(stream,day,_id)) WITHOUT ROWID");
            staged.execSQL("CREATE INDEX tiarca_history_private ON tiarca_history(private_owner,day,_id) WHERE stream='p' AND type<>-1");
            staged.execSQL("CREATE TABLE tiarca_private_peers(day INTEGER NOT NULL,owner TEXT NOT NULL,nick TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(day,owner)) WITHOUT ROWID");
            staged.execSQL("CREATE TABLE history_imports(day INTEGER PRIMARY KEY,fingerprint TEXT NOT NULL)");
            staged.setVersion(VERSION);
            staged.close();staged=null;
            db.execSQL("ATTACH DATABASE ? AS backup_stage",new Object[]{destination.getAbsolutePath()});
            try {
                db.beginTransaction();
                try {
                    if(privateStream) {
                        db.execSQL("INSERT INTO backup_stage.tiarca_history SELECT * FROM main.tiarca_history WHERE stream='p'");
                        db.execSQL("INSERT INTO backup_stage.tiarca_private_peers SELECT * FROM main.tiarca_private_peers");
                    }
                    if(publicStream)
                        db.execSQL("INSERT INTO backup_stage.tiarca_history SELECT * FROM main.tiarca_history WHERE stream LIKE 'c:%'");
                    db.setTransactionSuccessful();
                } finally {db.endTransaction();}
            } finally {db.execSQL("DETACH DATABASE backup_stage");}
        } catch(android.database.SQLException error) {
            throw new java.io.IOException("Unable to snapshot history streams",error);
        } finally {if(staged!=null)staged.close();}
    }

    synchronized void mergeStreams(File source,boolean privateStream,boolean publicStream,boolean replace)
            throws java.io.IOException {
        if(!privateStream&&!publicStream)throw new java.io.IOException("No history stream selected");
        open();
        db.execSQL("ATTACH DATABASE ? AS backup_stage",new Object[]{source.getAbsolutePath()});
        try {
            db.beginTransaction();
            try {
                if(privateStream&&replace) {
                    db.delete(HISTORY,"stream='p'",null);
                    db.delete("tiarca_private_peers",null,null);
                }
                if(publicStream&&replace)db.delete(HISTORY,"stream LIKE 'c:%'",null);
                try(Cursor conflict=db.rawQuery("SELECT 1 FROM main.history_imports local JOIN backup_stage.history_imports incoming USING(day) WHERE local.fingerprint<>incoming.fingerprint LIMIT 1",null)) {
                    if(conflict.moveToFirst()&&!replace)
                        throw new java.io.IOException("History import fingerprint conflicts with local state");
                }
                if(replace)db.delete("history_imports",null,null);
                db.execSQL((replace?"INSERT OR REPLACE":"INSERT OR IGNORE")+
                        " INTO main.history_imports SELECT * FROM backup_stage.history_imports");
                String mode=replace?"INSERT OR REPLACE":"INSERT OR IGNORE";
                if(privateStream) {
                    db.execSQL(mode+" INTO main.tiarca_history SELECT * FROM backup_stage.tiarca_history WHERE stream='p'");
                    db.execSQL(mode+" INTO main.tiarca_private_peers SELECT * FROM backup_stage.tiarca_private_peers");
                }
                if(publicStream)
                    db.execSQL(mode+" INTO main.tiarca_history SELECT * FROM backup_stage.tiarca_history WHERE stream LIKE 'c:%'");
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
        } catch(android.database.SQLException error) {
            throw new java.io.IOException("Unable to restore history streams",error);
        } finally {db.execSQL("DETACH DATABASE backup_stage");}
    }

    synchronized void clearStreams(boolean privateStream,boolean publicStream) throws java.io.IOException {
        open();db.beginTransaction();
        try {
            if(privateStream){db.delete(HISTORY,"stream='p'",null);db.delete("tiarca_private_peers",null,null);}
            if(publicStream)db.delete(HISTORY,"stream LIKE 'c:%'",null);
            db.setTransactionSuccessful();
        } catch(SQLiteException error){throw new java.io.IOException("Unable to clear selected history streams",error);}
        finally {db.endTransaction();}
    }

    public static void validateSnapshot(File source) throws java.io.IOException {
        if(source==null||!source.isFile()||source.length()==0)
            throw new SnapshotValidationException("HISTORY_SNAPSHOT_MISSING","History snapshot is missing");
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(source.getPath(),null,SQLiteDatabase.OPEN_READONLY)) {
            if(db.getVersion()!=VERSION)throw new SnapshotValidationException(
                    "HISTORY_SNAPSHOT_VERSION","Unsupported history snapshot version");
            try(Cursor c=db.rawQuery("PRAGMA quick_check",null)) {
                if(!c.moveToFirst()||!"ok".equalsIgnoreCase(c.getString(0))||c.moveToNext())
                    throw new SnapshotValidationException("HISTORY_SNAPSHOT_INTEGRITY",
                            "History snapshot integrity check failed");
            }
            java.util.Set<String> tables=new java.util.HashSet<>();
            try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'",null)) {
                while(c.moveToNext())tables.add(c.getString(0));
            }
            tables.remove("android_metadata");
            tables.remove("android_metadata");
            if(!tables.equals(new java.util.HashSet<>(java.util.Arrays.asList("tiarca_history","tiarca_private_peers","history_imports"))))
                throw new SnapshotValidationException("HISTORY_SNAPSHOT_SCHEMA","Unexpected history snapshot schema");
            try(Cursor c=db.rawQuery("SELECT 1 FROM tiarca_history WHERE type<>-1 AND stream='p' AND private_owner='' LIMIT 1",null)) {
                if(c.moveToFirst())throw new SnapshotValidationException("HISTORY_PRIVATE_OWNER_MISSING",
                        "Active private history row has no owner");
            }
            try(Cursor c=db.rawQuery("SELECT 1 FROM tiarca_history WHERE type<>-1 AND stream<>'p' AND private_owner<>'' LIMIT 1",null)) {
                if(c.moveToFirst())throw new SnapshotValidationException("HISTORY_PUBLIC_OWNER_PRESENT",
                        "Active public history row carries a private owner");
            }
        } catch(SQLiteException error){throw new SnapshotValidationException("HISTORY_SNAPSHOT_SQLITE_READ",
                "Cannot validate history snapshot",error);}
    }

    public static java.util.Set<String> privateOwners(File source) throws java.io.IOException {
        validateSnapshot(source);
        java.util.Set<String> result=new java.util.HashSet<>();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(source.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor c=db.rawQuery("SELECT DISTINCT private_owner FROM tiarca_history"
                    +" WHERE stream='p' AND type<>-1 AND private_owner<>''",null)) {
            while(c.moveToNext())result.add(c.getString(0));
            return result;
        } catch(android.database.SQLException error){throw new java.io.IOException("Cannot inspect staged PVT owners",error);}
    }

    static java.util.Set<String> livePrivateOwners(File source) throws java.io.IOException {
        if(source==null||!source.isFile())throw new java.io.IOException("Live history database unavailable");
        java.util.Set<String> result=new java.util.HashSet<>();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(source.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor integrity=db.rawQuery("PRAGMA quick_check",null)) {
            if(!integrity.moveToFirst()||!"ok".equalsIgnoreCase(integrity.getString(0)))
                throw new java.io.IOException("Live history database integrity check failed");
            if(!tableExists(db,HISTORY)||!tableExists(db,"tiarca_private_peers"))
                throw new java.io.IOException("Live history schema is incomplete");
            try(Cursor c=db.rawQuery("SELECT DISTINCT private_owner FROM "+HISTORY
                    +" WHERE stream='p' AND type<>-1 AND private_owner<>''",null)) {
                while(c.moveToNext())result.add(c.getString(0));
            }
            return result;
        } catch(SQLiteException error){throw new java.io.IOException("Cannot inspect live private history",error);}
    }

    private static boolean tableExists(SQLiteDatabase db,String table) {
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})) {
            return c.moveToFirst();
        }
    }

    private static String quote(String s){return DatabaseUtils.sqlEscapeString(s);}
    private static String stream(String channel,PrivateHistoryScope scope){return scope==null?"c:"+channel:"p";}
    private static String selection(String channel,PrivateHistoryScope scope){
        String where="stream="+quote(stream(channel,scope));
        if(scope==null)return where;
        List<String> owners=new ArrayList<>();
        for(String owner:scope.visibleOwners)owners.add(quote(owner));
        return where+" AND private_owner IN ("+String.join(",",owners)+")";
    }

    private static String boundary(long day,long id,boolean newer) {
        return "(day,_id)"+(newer?">":"<")+"("+day+","+id+")";
    }

    /** Commit the copy and a restart marker together; remove the source
     * only after the transaction and DETACH succeed. No SQL writes to legacy. */
    synchronized int importDaily(File source,long day) {
        open();
        String fingerprint=fingerprint(source);
        try(Cursor c=db.rawQuery("SELECT fingerprint FROM history_imports WHERE day=?",
                new String[]{Long.toString(day)})) {
            if(c.moveToFirst()) {
                if(!fingerprint.equals(c.getString(0)))
                    throw new IllegalStateException("Previously imported daily file has changed");
                removeImported(source);
                return 0;
            }
        }
        db.disableWriteAheadLogging();
        db.execSQL("ATTACH DATABASE ? AS legacy",new Object[]{source.getAbsolutePath()});
        int discarded=0;
        try {
            long version=DatabaseUtils.longForQuery(db,"PRAGMA legacy.user_version",null);
            if(version>4||version<0)throw new IllegalStateException("Unsupported daily history schema");
            List<String> tables=new ArrayList<>();
            try(Cursor c=db.rawQuery("SELECT name FROM legacy.sqlite_master WHERE type='table'",null)){
                while(c.moveToNext())tables.add(c.getString(0));
            }
            db.beginTransaction();
            try {
                for(String table:tables) {
                    if(table.regionMatches(true,0,"messages_",0,9)) {
                        if(version>=3)copyRows(table,quote("c:"+table.substring(9)),"''",day);
                        else discarded++;
                    } else if("tiarca_private_history_v2".equals(table))
                        copyRows(table,"'p'","private_owner",day);
                    else if(HISTORY.equals(table)&&version==4)
                        copyRows(table,"stream","private_owner",day);
                    else if("tiarca_private_peers".equals(table))
                        db.execSQL("INSERT INTO main.tiarca_private_peers(day,owner,nick,at)"
                                +" SELECT ?,owner,nick,at FROM legacy.tiarca_private_peers",new Object[]{day});
                    else if(!"android_metadata".equals(table)&&!"sqlite_sequence".equals(table))
                        throw new IllegalStateException("Unknown daily history table: "+table);
                }
                db.execSQL("INSERT INTO history_imports VALUES(?,?)",new Object[]{day,fingerprint});
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
        } finally {db.execSQL("DETACH DATABASE legacy");}
        removeImported(source);
        return discarded;
    }

    private void copyRows(String table,String stream,String owner,long day) {
        db.execSQL("INSERT INTO main.tiarca_history(stream,day,_id,"+COLUMNS+",private_owner)"
                +" SELECT "+stream+",?,_id,"+COLUMNS+","+owner+" FROM legacy."+quote(table),new Object[]{day});
    }

    // A restart may remove an already committed source only if it is still
    // the same database, including any uncheckpointed WAL/rollback journal.
    private static String fingerprint(File source) {
        try {
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer=new byte[32768];
            for(String suffix:new String[]{"","-wal","-journal"}){
                File part=new File(source.getPath()+suffix);
                digest.update((suffix+":"+part.length()+":").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if(!part.exists())continue;
                try(java.io.InputStream in=new java.io.FileInputStream(part)){
                    int n;while((n=in.read(buffer))!=-1)digest.update(buffer,0,n);
                }
            }
            return android.util.Base64.encodeToString(digest.digest(),android.util.Base64.NO_WRAP);
        }catch(java.io.IOException|java.security.NoSuchAlgorithmException e){
            throw new IllegalStateException("Cannot verify daily history source",e);
        }
    }

    private void removeImported(File source) {
        SQLiteDatabase.deleteDatabase(source);
        if(source.exists())throw new IllegalStateException("Imported history could not be removed");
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


    static final class Write {
        final long day;final String channel;final MessageInfo message;final PrivateHistoryScope scope;
        Write(long day,String channel,MessageInfo message,PrivateHistoryScope scope){
            this.day=day;this.channel=channel;this.message=message;this.scope=scope;
        }
    }

    /** Only thrown after a confirmed rollback. Never retry an uncertain COMMIT. */
    static final class BatchRollback extends RuntimeException {
        BatchRollback(RuntimeException cause){super(cause);}
    }

    private long insertRow(Write row,Map<String,Long> highWater){
        long day=row.day;String channel=row.channel;MessageInfo message=row.message;PrivateHistoryScope scope=row.scope;
        String stream=stream(channel,scope);
        if(insert==null)insert=db.compileStatement("INSERT INTO "+HISTORY+" ("+COLUMNS+",stream,day,private_owner,_id)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?)");
        try {
            // SQLite NOCASE folds only ASCII. Never reuse IDs across non-equivalent streams.
            String key=highWater==null||stream.indexOf('\0')>=0?null:day+":"+asciiFold(stream);
            Long last=key==null?null:highWater.get(key);
            long id;
            if(last!=null)id=last+1;
            else{
                if(nextId==null)nextId=db.compileStatement("SELECT coalesce(max(_id),0)+1 FROM "+HISTORY+" WHERE stream=? AND day=?");
                try{
                    nextId.bindString(1,stream);nextId.bindLong(2,day);id=nextId.simpleQueryForLong();
                }finally{nextId.clearBindings();}
            }
            bindMessage(insert,message);
            insert.bindString(7,stream);insert.bindLong(8,day);insert.bindString(9,scope==null?"":scope.owner);
            insert.bindLong(10,id);insert.execute();
            if(key!=null)highWater.put(key,id);
            if(scope!=null&&message.isChatMessage()){
                long at=message.getDate().getTime();
                if(peerUpdate==null)peerUpdate=db.compileStatement(
                        "UPDATE tiarca_private_peers SET nick=?,at=? WHERE day=? AND owner=? AND at<=?");
                try{
                    peerUpdate.bindString(1,channel);peerUpdate.bindLong(2,at);peerUpdate.bindLong(3,day);
                    peerUpdate.bindString(4,scope.owner);peerUpdate.bindLong(5,at);
                    if(peerUpdate.executeUpdateDelete()==0){
                        if(peerInsert==null)peerInsert=db.compileStatement("INSERT OR IGNORE INTO tiarca_private_peers VALUES(?,?,?,?)");
                        try{
                            peerInsert.bindLong(1,day);peerInsert.bindString(2,scope.owner);
                            peerInsert.bindString(3,channel);peerInsert.bindLong(4,at);peerInsert.execute();
                        }finally{peerInsert.clearBindings();}
                    }
                }finally{peerUpdate.clearBindings();}
            }
            return id;
        }finally{insert.clearBindings();}
    }

    private static String asciiFold(String stream){
        char[] chars=null;
        for(int i=0;i<stream.length();i++){
            char c=stream.charAt(i);
            if(c>='A'&&c<='Z'){
                if(chars==null)chars=stream.toCharArray();
                chars[i]=(char)(c+('a'-'A'));
            }
        }
        return chars==null?stream:new String(chars);
    }

    synchronized long addMessage(long day,String channel,MessageInfo message,PrivateHistoryScope scope) {
        open();db.beginTransaction();
        try{
            long id=insertRow(new Write(day,channel,message,scope),null);
            db.setTransactionSuccessful();return id;
        }finally{db.endTransaction();}
    }

    synchronized long[] addBatch(List<Write> rows){
        open();long[] ids=new long[rows.size()];
        RuntimeException failure=null;
        db.beginTransaction();
        try{
            Map<String,Long> highWater=new HashMap<>();
            for(int i=0;i<ids.length;i++)ids[i]=insertRow(rows.get(i),highWater);
            db.setTransactionSuccessful();
        }catch(RuntimeException e){failure=e;}
        finally{db.endTransaction();}
        if(failure!=null)throw new BatchRollback(failure);
        return ids;
    }

    /** One range query across retained days; return messages in display order. */
    synchronized MessageQueryResult page(String channel,long day,int id,int limit,boolean newer,
            MessageFilterOptions options,PrivateHistoryScope scope) {
        open();
        String order=newer?" ASC":" DESC";
        StringBuilder q=new StringBuilder("SELECT _id,").append(COLUMNS).append(",day FROM ").append(HISTORY)
                .append(" WHERE type<>-1 AND ").append(selection(channel,scope));
        if(day>=0)q.append(" AND ").append(boundary(day,id,newer));
        if(options!=null){
            appendTypeFilter(q,options.excludeMessageTypes,true);
            appendTypeFilter(q,options.restrictToMessageTypes,false);
        }
        q.append(" ORDER BY day").append(order).append(",_id").append(order).append(" LIMIT ").append(limit);
        try(Cursor c=db.rawQuery(q.toString(),null)){
            List<MessageInfo> messages=new ArrayList<>(c.getCount());
            List<MessageId> ids=new ArrayList<>(c.getCount());
            while(c.moveToNext()){
                messages.add(readMessage(c));
                ids.add(new SQLiteMessageStorageApi.MyMessageId(c.getLong(7),c.getInt(0),scope));
            }
            if(!newer){Collections.reverse(messages);Collections.reverse(ids);}
            return new MessageQueryResult(messages,ids,-1);
        }
    }

    synchronized MessageInfo exact(String channel,long day,int id,PrivateHistoryScope scope) {
        open();
        try(Cursor c=db.rawQuery("SELECT _id,"+COLUMNS+" FROM "+HISTORY
                +" WHERE day=? AND _id=? AND type<>-1 AND "+selection(channel,scope),
                new String[]{Long.toString(day),Integer.toString(id)})){
            return c.moveToFirst()?readMessage(c):null;
        }
    }

    synchronized SQLiteMessageStorageApi.ReplyOriginal findReplyOriginal(String channel,long day,int before,
            String ircId,boolean status,PrivateHistoryScope scope) {
        open();
        String q="SELECT _id,"+COLUMNS+",day FROM "+HISTORY+" WHERE "+selection(channel,scope)
                +" AND type IN(0,1,2) AND instr(extra,?)>0 AND "+boundary(day,before,false)
                +" ORDER BY day DESC,_id DESC";
        try(Cursor c=db.rawQuery(q,new String[]{MessageStorageHelper.replyLookupNeedle(ircId)})){
            while(c.moveToNext()){
                MessageInfo m=readMessage(c);
                if(ircId.equals(m.getIrcMessageId())&&m.isStatusMessage()==status&&m.getSender()!=null&&m.getMessage()!=null)
                    return new SQLiteMessageStorageApi.ReplyOriginal(new SQLiteMessageStorageApi.MyMessageId(c.getLong(7),c.getInt(0),scope),m);
            }
        }
        return null;
    }

    synchronized boolean updateOutgoingMessage(String channel,long day,long id,MessageInfo previous,
            MessageInfo replacement,PrivateHistoryScope scope){
        open();
        try(SQLiteStatement s=db.compileStatement("UPDATE "+HISTORY+" SET sender_data=?,sender_uuid=?,date=?,text=?,type=?,extra=?"
                +" WHERE day=? AND _id=? AND type<>-1 AND extra=? AND "+selection(channel,scope))){
            bindMessage(s,replacement);s.bindLong(7,day);s.bindLong(8,id);
            s.bindString(9,MessageStorageHelper.serializeExtraData(previous));
            return s.executeUpdateDelete()==1;
        }
    }

    private void secureDelete(){
        try(Cursor c=db.rawQuery("PRAGMA secure_delete=ON",null)){c.moveToFirst();}
    }

    private void erase(String where,String[] args){
        String high="(SELECT max(h._id) FROM "+HISTORY+" h WHERE h.stream="+HISTORY+".stream AND h.day="+HISTORY+".day)";
        db.delete(HISTORY,where+" AND _id<>"+high,args);
        db.execSQL("UPDATE "+HISTORY+" SET sender_data=NULL,sender_uuid=NULL,date=0,text=NULL,type=-1,extra=NULL,private_owner='' WHERE "+where,args);
        db.execSQL("DELETE FROM "+HISTORY+" WHERE type=-1 AND _id<>"+high);
    }

    synchronized void removeMessageRange(String channel,long day,long first,long last,PrivateHistoryScope scope){
        open();secureDelete();db.beginTransaction();
        try{
            erase(selection(channel,scope)+" AND day=? AND _id>=? AND _id<=?",
                    new String[]{Long.toString(day),Long.toString(first),Long.toString(last)});
            if(scope!=null)db.execSQL("DELETE FROM tiarca_private_peers WHERE day=? AND NOT EXISTS(SELECT 1 FROM "
                    +HISTORY+" h WHERE h.stream='p' AND h.day=tiarca_private_peers.day AND h.private_owner=tiarca_private_peers.owner"
                    +" AND h.type IN(0,1,2))",new Object[]{day});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    static final class Slice {
        final long day;
        final PrivateHistoryEntry entry;
        Slice(long day,PrivateHistoryEntry entry){this.day=day;this.entry=entry;}
    }

    synchronized void inventory(boolean privateRows,java.util.function.Consumer<Slice> consumer){
        open();
        String owner=privateRows?"h.private_owner":"substr(h.stream,3)";
        String nick=privateRows?"coalesce(p.nick,'')":owner;
        try(Cursor c=db.rawQuery("SELECT h.day,"+owner+","+nick+","
                +"coalesce(max(CASE WHEN h.type IN(0,1,2) THEN h.date END),0),"
                +"sum(CASE WHEN h.type IN(0,1,2) THEN 1 ELSE 0 END),"
                +"sum(coalesce(length(CAST(h.text AS BLOB)),0)+coalesce(length(CAST(h.sender_data AS BLOB)),0)"
                +"+coalesce(length(h.sender_uuid),0)+coalesce(length(CAST(h.extra AS BLOB)),0)+length(h.private_owner)+24)"
                +" FROM "+HISTORY+" h "+(privateRows?"LEFT JOIN tiarca_private_peers p ON p.day=h.day AND p.owner=h.private_owner ":"")
                +"WHERE h.type<>-1 AND h.stream"+(privateRows?"='p'":"<>'p'")
                +" GROUP BY h.day,"+(privateRows?"h.private_owner":"h.stream")+" ORDER BY h.day",null)){
            while(c.moveToNext())consumer.accept(new Slice(c.getLong(0),new PrivateHistoryEntry(
                    privateRows?c.getString(1):channelHistoryKey(c.getString(1)),c.getString(2),
                    c.getLong(3),c.getLong(4),c.getLong(5))));
        }
    }

    synchronized Map<Long,Set<String>> privatePeerOwners(){
        open();
        Map<Long,Set<String>> rows=new TreeMap<>();
        try(Cursor c=db.rawQuery("SELECT day,owner FROM tiarca_private_peers",null)){
            while(c.moveToNext())rows.computeIfAbsent(c.getLong(0),k->new HashSet<>()).add(c.getString(1));
        }
        return rows;
    }

    public static String channelHistoryKey(String channel) {
        if(channel==null)return "null";
        StringBuilder key=new StringBuilder(channel.length());
        for(int i=0;i<channel.length();i++) {
            char ch=channel.charAt(i);
            key.append(ch>='A'&&ch<='Z'?(char)(ch+('a'-'A')):ch);
        }
        return key.toString();
    }


    /** Remove expired rows without deleting the newer part of an active history. */
    synchronized int deleteExpiredMessages(long channelCutoff,long privateCutoff,
            Set<String> protectedChannels,Set<String> protectedOwners) {
        open();secureDelete();db.beginTransaction();
        int before;
        try {
            before=(int)android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM "+HISTORY+" WHERE type<>-1",null);
            if(channelCutoff>0)eraseExpired(channelCutoff,protectedChannels,false);
            if(privateCutoff>0)eraseExpired(privateCutoff,protectedOwners,true);
            db.execSQL("DELETE FROM tiarca_private_peers WHERE NOT EXISTS(SELECT 1 FROM "
                    +HISTORY+" h WHERE h.stream='p' AND h.day=tiarca_private_peers.day"
                    +" AND h.private_owner=tiarca_private_peers.owner AND h.type IN(0,1,2))");
            int after=(int)android.database.DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM "+HISTORY+" WHERE type<>-1",null);
            db.setTransactionSuccessful();
            return before-after;
        } finally {db.endTransaction();}
    }

    private void eraseExpired(long cutoff,Set<String> protectedValues,boolean privateRows) {
        // Work in batches of explicitly eligible histories, so SQLite's bind limit
        // is not affected by a large number of protected entries.
        List<String> eligible=new ArrayList<>();
        String column=privateRows?"private_owner":"stream";
        String stream=privateRows?"stream='p'":"stream<>'p'";
        try(Cursor c=db.rawQuery("SELECT DISTINCT "+column+" FROM "+HISTORY
                +" WHERE "+stream+" AND type<>-1 AND date<?",new String[]{Long.toString(cutoff)})) {
            while(c.moveToNext()) {
                String value=c.getString(0);
                String key=privateRows?value:channelHistoryKey(value.startsWith("c:")?value.substring(2):value);
                if(!protectedValues.contains(key))eligible.add(value);
            }
        }
        for(int i=0;i<eligible.size();i+=250) {
            List<String> batch=eligible.subList(i,Math.min(i+250,eligible.size()));
            String[] args=new String[batch.size()+1];args[0]=Long.toString(cutoff);
            for(int j=0;j<batch.size();j++)args[j+1]=batch.get(j);
            erase(stream+" AND type<>-1 AND date<? AND "+column+" IN ("
                    +String.join(",",Collections.nCopies(batch.size(),"?"))+")",args);
        }
    }

    synchronized void deleteHistories(long day,Set<String> channels,Set<String> owners){
        if(channels.isEmpty()&&owners.isEmpty())return;
        open();secureDelete();db.beginTransaction();
        try{
            eraseOwners(day,channels,false);eraseOwners(day,owners,true);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    private void eraseOwners(long day,Set<String> owners,boolean privateRows){
        List<String> selected=new ArrayList<>();
        for(String owner:owners)selected.add(privateRows?owner:stream(owner,null));
        for(int i=0;i<selected.size();i+=250){
            String[] args=selected.subList(i,Math.min(i+250,selected.size())).toArray(new String[0]);
            String in=" IN ("+String.join(",",Collections.nCopies(args.length,"?"))+")";
            String date=day<0?"":"day="+day+" AND ";
            erase(date+(privateRows?"stream='p' AND private_owner":"stream")+in,args);
            if(privateRows)db.delete("tiarca_private_peers",date+"owner"+in,args);
        }
    }

    synchronized int prune(long today){return prune(today,true);}

    synchronized int prune(long today,boolean compact){
        open();secureDelete();db.beginTransaction();
        int days;
        try{
            String empty="day IN (SELECT day FROM "+HISTORY+" WHERE day<"+today+" GROUP BY day HAVING sum(type<>-1)=0)";
            days=(int)DatabaseUtils.longForQuery(db,"SELECT count(DISTINCT day) FROM "+HISTORY+" WHERE "+empty,null);
            db.delete("tiarca_private_peers",empty,null);
            db.delete(HISTORY,empty,null);
            // Remove orphan-only metadata from past days without any rows.
            db.execSQL("DELETE FROM tiarca_private_peers WHERE day<? AND day NOT IN (SELECT day FROM "+HISTORY+")",new Object[]{today});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        if(compact)compact();
        return days;
    }

    synchronized long occupiedBytes(){open();return SQLiteCompactionPolicy.occupiedBytes(db);}

    private void compact(){
        try{
            if(!SQLiteCompactionPolicy.shouldCompact(db))return;
            closeStatements();
            db.execSQL("VACUUM");
        }catch(SQLiteException e){android.util.Log.w("PrivateHistory","Compaction deferred",e);}
    }
}
