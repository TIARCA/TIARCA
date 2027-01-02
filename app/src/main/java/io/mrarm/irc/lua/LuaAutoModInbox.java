package io.mrarm.irc.lua;
import android.database.sqlite.SQLiteException;

import android.content.ContentValues;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Private FIFO. A secondary file preserves admissions if primary writes fail. */
final class LuaAutoModInbox extends SQLiteOpenHelper {
    private static final long RECOVERY_ID=1L<<62;
    private final LuaAutoModInbox recovery;
    private boolean spill;
    // A cached FIFO is either complete or a bounded prefix. When a prefix
    // is exhausted, discard it and query SQLite again before declaring empty.
    private final java.util.Set<String> partial=new java.util.HashSet<>();
    private final java.util.LinkedHashMap<String,java.util.ArrayDeque<Row>> known=new java.util.LinkedHashMap<String,java.util.ArrayDeque<Row>>(16,.75f,true){
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String,java.util.ArrayDeque<Row>> e){
            if(size()<=32)return false;
            partial.remove(e.getKey());return true;
        }
        @Override public java.util.ArrayDeque<Row> remove(Object key){partial.remove(key);return super.remove(key);}
        @Override public void clear(){super.clear();partial.clear();}
    };
    private long headQueries,emptyHits,rowHits;
    private void rememberEmpty(String script){if(!spill){partial.remove(script);known.put(script,new java.util.ArrayDeque<>());}}
    private Row cachedHead(java.util.ArrayDeque<Row> queue){
        Row row=queue.peekFirst();
        if(row==null)emptyHits++;else rowHits++;
        return row;
    }
    synchronized long[] headCounters(){return new long[]{headQueries,emptyHits,rowHits};}
    private void publishRows(List<ContentValues> batch,long[] ids){
        for(int i=0;i<ids.length;i++){
            ContentValues v=batch.get(i);
            String script=v.getAsString("script");
            java.util.ArrayDeque<Row> queue=known.get(script);
            if(queue==null)continue;
            if(ids[i]<=0){known.remove(script);continue;}
            // New inserts follow every row already in an incomplete prefix.
            if(partial.contains(script))continue;
            String sender=v.getAsString("sender"),text=v.getAsString("text");
            if(queue.size()>=8||sender.length()+text.length()>8192){
                known.remove(script);continue;
            }
            queue.addLast(new Row(ids[i],v.getAsLong("at"),v.getAsLong("generation"),v.getAsInteger("policy"),
                    script,v.getAsString("hash"),v.getAsString("server"),v.getAsString("channel"),v.getAsString("nick"),
                    text,v.getAsString("source"),v.getAsString("session"),sender,v.getAsString("anchor"),
                    v.getAsLong("membership"),v.getAsLong("received"),""));
        }
    }
    private void forgetRemoved(List<Long> ids){
        java.util.Iterator<java.util.Map.Entry<String,java.util.ArrayDeque<Row>>> it=known.entrySet().iterator();
        while(it.hasNext()){
            java.util.Map.Entry<String,java.util.ArrayDeque<Row>> entry=it.next();
            java.util.ArrayDeque<Row> queue=entry.getValue();
            queue.removeIf(row->ids.contains(row.id));
            if(queue.isEmpty()&&partial.remove(entry.getKey()))it.remove();
        }
    }
    private void rememberFetched(String script,List<Row> rows){
        if(spill)return;
        int count=Math.min(8,rows.size());
        for(int i=0;i<count;i++){
            Row row=rows.get(i);
            if(row.senderJson.length()+row.text.length()>8192)return;
        }
        if(rows.size()>count)partial.add(script);else partial.remove(script);
        known.put(script,new java.util.ArrayDeque<>(rows.subList(0,count)));
    }
    // Private commands and other session-only events must not be readable
    // from residual SQLite pages after process death.
    private static final SecretKey transientKey=newTransientKey();
    private static SecretKey newTransientKey(){
        byte[] key=new byte[16];new java.security.SecureRandom().nextBytes(key);
        return new SecretKeySpec(key,"AES");
    }
    private static String seal(String value){
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,transientKey);
            return "~"+Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+
                    Base64.encodeToString(c.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
        }catch(GeneralSecurityException failure){throw new IllegalStateException("Cannot seal transient event",failure);}
    }
    private static String open(String value) throws IOException{
        try{
            int sep=value.indexOf(':');
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,transientKey,
                    new GCMParameterSpec(128,Base64.decode(value.substring(1,sep),Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(value.substring(sep+1),Base64.NO_WRAP)),
                    StandardCharsets.UTF_8);
        }catch(GeneralSecurityException|RuntimeException failure){throw new IOException("Expired transient event",failure);}
    }

    static final class Payload {
        final String event,type,source,ident,host;
        String channel,nick,text;
        final int epoch;
        final String[] sender;
        Payload(String event,String type,String source,String ident,String host,String[] sender,int epoch){
            this.event=event;this.type=type;this.source=source;this.ident=ident;this.host=host;this.sender=sender;this.epoch=epoch;
        }
        String encode(boolean durable,String channel,String nick,String text){
            JSONArray fields=new JSONArray();
            if(sender!=null)for(String s:sender)fields.put(s==null?"":s);
            JSONArray a=new JSONArray().put(fields).put(event).put(type).put(source)
                    .put(ident==null?"":ident).put(host==null?"":host).put(epoch);
            return durable?a.toString():seal(a.put(channel).put(nick).put(text).toString());
        }
        static Payload decode(String json,Row row) throws IOException {
            try{
                boolean encrypted=json.startsWith("~");
                JSONArray a=new JSONArray(encrypted?open(json):json),fields=a.optJSONArray(0);
                boolean legacy=fields==null;
                if(legacy)fields=a;
                if(fields.length()!=0&&fields.length()!=5&&fields.length()!=LuaArchiveIdentity.CAPTURE_FIELDS)
                    throw new JSONException("Invalid sender");
                String[] sender=fields.length()==0?null:new String[fields.length()];
                if(sender!=null)for(int i=0;i<sender.length;i++)sender[i]=fields.getString(i);
                Payload p=legacy?new Payload("message","normal",row.source,"","",sender,-1):
                        new Payload(a.getString(1),a.getString(2),a.getString(3),a.getString(4),a.getString(5),sender,a.optInt(6,-1));
                p.channel=encrypted?a.getString(7):row.channel;
                p.nick=encrypted?a.getString(8):row.nick;p.text=encrypted?a.getString(9):row.text;
                return p;
            }catch(JSONException failure){throw new IOException("Invalid Lua inbox payload",failure);}
        }
    }

    static final class Row {
        final long id,at,generation,membership,receivedNanos;
        final int policy;
        final String script,hash,server,channel,nick,text,source,session,anchor,plan;
        private final String senderJson;
        Row(long id,long at,long generation,int policy,String script,String hash,
            String server,String channel,String nick,String text,String source,String session,String senderJson,
            String anchor,long membership,long receivedNanos,String plan) {
            this.id=id;this.at=at;this.generation=generation;this.policy=policy;
            this.script=script;this.hash=hash;this.server=server;this.channel=channel;
            this.nick=nick;this.text=text;this.source=source;this.session=session;this.senderJson=senderJson;
            this.anchor=anchor;this.membership=membership;this.receivedNanos=receivedNanos;this.plan=plan;
        }
        Payload payload() throws IOException{return Payload.decode(senderJson,this);}
    }

    LuaAutoModInbox(Context context) {
        this(context,new File(context.getNoBackupFilesDir(),"automod-inbox.sqlite"));
    }
    LuaAutoModInbox(Context context,File file) {
        this(context,file,false);
    }
    private LuaAutoModInbox(Context context,File file,boolean secondary) {
        super(context,file.getAbsolutePath(),null,3,
                db->android.util.Log.e("TIARCA-Lua","Inbox corruption; retained for recovery"));
        recovery=secondary?null:new LuaAutoModInbox(context,new File(file.getPath()+".recovery"),true);
        setWriteAheadLoggingEnabled(true);
    }
    @Override public synchronized void close(){
        known.clear();super.close();
        if(recovery!=null)recovery.close();
    }
    synchronized boolean recovering(){return spill;}
    long diskBytes(){
        return io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy.diskBytes(new File(getDatabaseName()))
                +(recovery==null?0:recovery.diskBytes());
    }

    /** Only the serial coordinator calls this outside inbox transactions. */
    synchronized boolean compactFreedPages() {
        boolean secondary=recovery!=null&&recovery.compactFreedPages();
        if(!new File(getDatabaseName()).exists())return secondary;
        try {
            return io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy.compactIfNeeded(getWritableDatabase())||secondary;
        } catch(SQLiteException failure) {
            android.util.Log.w("TIARCA-Lua","Inbox compaction deferred; pages remain reusable",failure);
            return secondary;
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inbox(id INTEGER PRIMARY KEY AUTOINCREMENT,session TEXT NOT NULL,"
                +"script TEXT NOT NULL,hash TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"nick TEXT NOT NULL,text TEXT NOT NULL,source TEXT NOT NULL,at INTEGER NOT NULL,"
                +"generation INTEGER NOT NULL,policy INTEGER NOT NULL,sender TEXT NOT NULL,"
                +"anchor TEXT NOT NULL DEFAULT '',membership INTEGER NOT NULL DEFAULT 0,"
                +"received INTEGER NOT NULL DEFAULT 0,plan TEXT NOT NULL DEFAULT '',UNIQUE(script,source))");
        db.execSQL("CREATE INDEX inbox_script ON inbox(script,id)");
        if(recovery==null)db.execSQL("INSERT INTO sqlite_sequence(name,seq) VALUES('inbox',?)",new Object[]{RECOVERY_ID});
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion==1) {
            db.execSQL("ALTER TABLE inbox ADD COLUMN anchor TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE inbox ADD COLUMN membership INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE inbox ADD COLUMN received INTEGER NOT NULL DEFAULT 0");
            db.execSQL("DROP INDEX IF EXISTS inbox_age");
            oldVersion=2;
        }
        if(oldVersion==2)db.execSQL("ALTER TABLE inbox ADD COLUMN plan TEXT NOT NULL DEFAULT ''");
        else throw new IllegalStateException("Unsupported inbox schema");
    }
    synchronized int beginSession(String session,List<LuaScriptStore.Script> scripts) {
        known.clear();
        ArrayList<String> args=new ArrayList<>();
        String where="1";
        for(LuaScriptStore.Script script:scripts)if(script.enabled){
            where+=" AND NOT(script=? AND hash=? AND (session=?"+
                    (script.allowStorage?" OR plan<>''"+(LuaScriptDispatcher.passiveInbox(script)?" OR session=''":""):"")+
                    "))";
            args.add(script.id);args.add(script.inboxKey());args.add(session);
        }
        int removed=0;
        if(recovery!=null&&new File(recovery.getDatabaseName()).exists()){
            removed=recovery.beginSession(session,scripts);
            spill=recovery.count()!=0;
        }
        try{return removed+getWritableDatabase().delete("inbox",where,args.toArray(new String[0]));}
        catch(SQLiteException failure){
            if(recovery==null)throw failure;
            switchToRecovery(failure);
            return removed;
        }
    }
    synchronized long add(String session,String script,String hash,String server,String channel,String nick,
             String text,String source,long at,long generation,int policy,Payload payload,
             String anchor,long membership,long receivedNanos) {
        return insertBatch(java.util.Collections.singletonList(values(session,script,hash,server,channel,nick,text,source,at,generation,policy,payload,anchor,membership,receivedNanos)))[0];
    }
    static ContentValues values(String session,String script,String hash,String server,String channel,String nick,
             String text,String source,long at,long generation,int policy,Payload payload,
             String anchor,long membership,long receivedNanos) {
        ContentValues v=new ContentValues();
        v.put("session",session);v.put("script",script);v.put("hash",hash);v.put("server",server);
        boolean durable=session.isEmpty();
        v.put("channel",durable?channel:"");v.put("nick",durable?nick:"");v.put("text",durable?text:"");
        v.put("source",source);v.put("at",at);v.put("generation",generation);v.put("policy",policy);
        v.put("sender",payload.encode(durable,channel,nick,text));
        v.put("anchor",anchor);v.put("membership",membership);v.put("received",receivedNanos);
        return v;
    }
    private void switchToRecovery(RuntimeException failure){
        if(spill)return;
        spill=true;known.clear();
        android.util.Log.w("TIARCA-Lua","Primary inbox unavailable; using recovery spool",failure);
    }
    synchronized long[] insertBatch(List<ContentValues> batch){
        if(spill)return recovery.insertBatch(batch);
        boolean commitRequested=false;
        try{
            SQLiteDatabase db=getWritableDatabase();
            long[] ids=new long[batch.size()];
            db.beginTransaction();
            try{
                for(int i=0;i<ids.length;i++)ids[i]=insert(db,batch.get(i));
                db.setTransactionSuccessful();commitRequested=true;
            }finally{db.endTransaction();}
            publishRows(batch,ids);
            return ids;
        }catch(SQLiteException failure){
            known.clear();
            // An uncertain COMMIT is retried on the same spool, using its unique source key.
            if(recovery==null||commitRequested)throw failure;
            switchToRecovery(failure);
            return recovery.insertBatch(batch);
        }catch(RuntimeException failure){
            known.clear();throw failure;
        }
    }
    private static long insert(SQLiteDatabase db,ContentValues v){
        long id=db.insertWithOnConflict("inbox",null,v,SQLiteDatabase.CONFLICT_IGNORE);
        if(id>=0)return id;
        try(Cursor c=db.rawQuery("SELECT id FROM inbox WHERE script=? AND source=?",
                new String[]{v.getAsString("script"),v.getAsString("source")})){
            if(c.moveToFirst())return -c.getLong(0);
        }
        throw new SQLiteException("Inbox insert not committed");
    }

    synchronized boolean hasPending(String script){
        java.util.ArrayDeque<Row> queue=known.get(script);
        if(queue!=null)return cachedHead(queue)!=null;
        headQueries++;
        try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM inbox WHERE script=? AND plan NOT LIKE 'J:%' LIMIT 1",new String[]{script})){
            if(c.moveToFirst()||spill&&recovery.hasPending(script))return true;
            rememberEmpty(script);return false;
        }
    }

    private static Row row(Cursor c){
        return new Row(c.getLong(0),c.getLong(1),c.getLong(2),c.getInt(3),c.getString(4),
                c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getString(9),
                c.getString(10),c.getString(11),c.getString(12),c.getString(13),c.getLong(14),c.getLong(15),c.getString(16));
    }
    private Cursor rows(String script,boolean journal,int limit){
        return getReadableDatabase().rawQuery("SELECT id,at,generation,policy,script,hash,server,channel,nick,text,source,session,sender,anchor,membership,received,plan"
                +" FROM inbox WHERE script=? AND plan "+(journal?"LIKE":"NOT LIKE")+" 'J:%' ORDER BY id LIMIT "+limit,new String[]{script});
    }
    synchronized Row first(String script){
        java.util.ArrayDeque<Row> queue=known.get(script);
        if(queue!=null)return cachedHead(queue);
        headQueries++;
        List<Row> fetched=new ArrayList<>(9);
        try(Cursor c=rows(script,false,spill?1:9)){while(c.moveToNext())fetched.add(row(c));}
        rememberFetched(script,fetched);
        return !fetched.isEmpty()?fetched.get(0):spill?recovery.first(script):null;
    }
    /** Read the next physical row without retiring the current one. */
    synchronized Row firstAfter(String script,long currentId) {
        if(recovery!=null && currentId>=RECOVERY_ID)
            return recovery.firstAfter(script,currentId);
        java.util.ArrayDeque<Row> queue=known.get(script);
        if(queue!=null){
            boolean found=false;
            for(Row item:queue){
                if(found)return item;
                if(item.id==currentId)found=true;
            }
            if(found&&!partial.contains(script))
                return spill?recovery.first(script):null;
        }
        headQueries++;
        try(Cursor c=getReadableDatabase().rawQuery(
                "SELECT id,at,generation,policy,script,hash,server,channel,nick,text,source,session,sender,anchor,membership,received,plan"
                +" FROM inbox WHERE script=? AND id>? AND plan NOT LIKE 'J:%' ORDER BY id LIMIT 1",
                new String[]{script,Long.toString(currentId)})){
            if(c.moveToFirst())return row(c);
        }
        return spill?recovery.first(script):null;
    }

    /** One indexed head lookup per eligible script in one SQLite cursor.
     * Primary FIFO always precedes the recovery spool; journal-only receipts are excluded. */
    synchronized java.util.Map<String,Row> firsts(List<String> scripts){
        java.util.Map<String,Row> result=new java.util.HashMap<>();
        List<String> unknown=new ArrayList<>(scripts.size());
        for(String script:scripts){
            java.util.ArrayDeque<Row> queue=known.get(script);
            if(queue==null)unknown.add(script);
            else {Row row=cachedHead(queue);if(row!=null)result.put(script,row);}
        }
        scripts=unknown;
        if(scripts.isEmpty())return result;
        if(scripts.size()==1){
            Row head=first(scripts.get(0));
            if(head!=null)result.put(head.script,head);
            return result;
        }
        headQueries++;
        String head="SELECT id FROM (SELECT id FROM inbox WHERE script=? AND plan NOT LIKE 'J:%' ORDER BY id LIMIT "+(spill?1:9)+")";
        String ids=String.join(" UNION ALL ",java.util.Collections.nCopies(scripts.size(),head));
        java.util.Map<String,List<Row>> fetched=new java.util.HashMap<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,at,generation,policy,script,hash,server,channel,nick,text,source,session,sender,anchor,membership,received,plan"
                +" FROM inbox WHERE id IN ("+ids+") ORDER BY id",scripts.toArray(new String[0]))){
            while(c.moveToNext()){
                Row r=row(c);result.putIfAbsent(r.script,r);
                fetched.computeIfAbsent(r.script,key->new ArrayList<>(9)).add(r);
            }
        }
        for(String script:scripts)rememberFetched(script,fetched.getOrDefault(script,java.util.Collections.emptyList()));
        if(spill){
            List<String> missing=new ArrayList<>(scripts);
            missing.removeAll(result.keySet());
            result.putAll(recovery.firsts(missing));
        }
        for(String script:scripts)if(!result.containsKey(script))rememberEmpty(script);
        return result;
    }
    // A J: plan is itself the durable receipt, exclusively for journal-only callbacks.
    synchronized List<Row> journalRows(String script){
        List<Row> result=new ArrayList<>();
        try(Cursor c=rows(script,true,32)){while(c.moveToNext())result.add(row(c));}
        if(spill&&result.size()<32)
            for(Row r:recovery.journalRows(script)){result.add(r);if(result.size()==32)break;}
        return result;
    }
    synchronized int removeRows(List<Row> rows){
        List<Long> ids=new ArrayList<>(rows.size());
        for(Row row:rows)ids.add(row.id);
        return removeIds(ids);
    }
    /** Discard durable journal-only appends inside an explicitly purged scope.
     * The dispatcher serializes this with journal flushes and new event delivery. */
    synchronized int removeJournalRows(String script,String server){
        int removed=removeJournalRowsLocal(script,server);
        if(recovery!=null)removed+=recovery.removeJournalRowsLocal(script,server);
        known.remove(script);partial.remove(script);
        if(recovery!=null){recovery.known.remove(script);recovery.partial.remove(script);}
        return removed;
    }
    private synchronized int removeJournalRowsLocal(String script,String server){
        String where="script=? AND plan LIKE 'J:%'";
        String[] args;
        if(server==null)args=new String[]{script};
        else {where+=" AND server=?";args=new String[]{script,server};}
        return getWritableDatabase().delete("inbox",where,args);
    }
    synchronized int removeIds(List<Long> rows){
        try{
        int count=0;
        for(boolean secondary:new boolean[]{false,true}){
            LuaAutoModInbox target=secondary?recovery:this;
            if(target==null)continue;
            StringBuilder ids=new StringBuilder();
            for(long id:rows)if(recovery==null||secondary==(id>=RECOVERY_ID)){
                if(ids.length()>0)ids.append(',');
                ids.append(id);
            }
            if(ids.length()>0)count+=target.getWritableDatabase().delete("inbox","id IN ("+ids+")",null);
        }
        forgetRemoved(rows);
        if(recovery!=null)recovery.forgetRemoved(rows);
        return count;
        }catch(RuntimeException failure){
            known.clear();if(recovery!=null)recovery.known.clear();throw failure;
        }
    }
    synchronized void plan(long id,String plan){
        // A journal-only plan removes an item from the visible FIFO. Other
        // plans may reintroduce a previously hidden row: invalidate conservatively.
        boolean journal=plan.startsWith("J:")||plan.startsWith("j:");
        if(!journal)known.clear();
        try{
            if(recovery!=null&&id>=RECOVERY_ID)recovery.plan(id,plan);
            else{
                ContentValues v=new ContentValues();v.put("plan",plan);
                if(getWritableDatabase().update("inbox",v,"id=?",new String[]{Long.toString(id)})!=1)
                    throw new SQLiteException("Inbox row missing");
            }
            if(journal)forgetRemoved(java.util.Collections.singletonList(id));
        }catch(RuntimeException failure){known.clear();throw failure;}
    }
    synchronized boolean remove(long id) {
        try{
            boolean removed=recovery!=null&&id>=RECOVERY_ID?recovery.remove(id):
                    getWritableDatabase().delete("inbox","id=?",new String[]{Long.toString(id)})!=0;
            forgetRemoved(java.util.Collections.singletonList(id));return removed;
        }catch(RuntimeException failure){known.clear();throw failure;}
    }
    private int delete(String where,String[] args){
        int n=spill?recovery.delete(where,args):0;
        return n+getWritableDatabase().delete("inbox",where,args);
    }
    synchronized int invalidateNetwork(String server,long generation) {
        known.clear();if(recovery!=null)recovery.known.clear();
        return delete("server=? AND generation<>? AND plan=''",new String[]{server,Long.toString(generation)});
    }
    synchronized int count() {
        return (int)android.database.DatabaseUtils.longForQuery(getReadableDatabase(),"SELECT count(*) FROM inbox",null)
                +(spill?recovery.count():0);
    }
}
