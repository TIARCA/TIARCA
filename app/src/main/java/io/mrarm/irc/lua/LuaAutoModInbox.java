package io.mrarm.irc.lua;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import java.io.File;
import java.io.IOException;

/** Private, non-backup spool of normal channel messages. The isolated VM may
 * die without losing the host's queue. A new host process retains only passive observations (empty session); live evidence is never reconstructed. */
final class LuaAutoModInbox extends SQLiteOpenHelper {


    static final class Row {
        final long id,at,generation,membership,receivedNanos;
        final int policy;
        final String script,hash,server,channel,nick,text,source,session,anchor;
        private final String senderJson;
        Row(long id,long at,long generation,int policy,String script,String hash,
            String server,String channel,String nick,String text,String source,String session,String senderJson,
            String anchor,long membership,long receivedNanos) {
            this.id=id;this.at=at;this.generation=generation;this.policy=policy;
            this.script=script;this.hash=hash;this.server=server;this.channel=channel;
            this.nick=nick;this.text=text;this.source=source;this.session=session;this.senderJson=senderJson;
            this.anchor=anchor;this.membership=membership;this.receivedNanos=receivedNanos;
        }
        String[] sender() throws IOException {
            try {
                JSONArray a=new JSONArray(senderJson);
                if(a.length()==0)return null;
                if(a.length()!=5&&a.length()!=LuaArchiveIdentity.CAPTURE_FIELDS)throw new JSONException("Invalid capture");
                String[] fields=new String[a.length()];
                for(int i=0;i<fields.length;i++)fields[i]=a.getString(i);
                return fields;
            } catch(JSONException invalid) {throw new IOException("Invalid AutoMod inbox row",invalid);}
        }
    }

    LuaAutoModInbox(Context context) {
        this(context,new File(context.getNoBackupFilesDir(),"automod-inbox.sqlite"));
    }
    LuaAutoModInbox(Context context,File file) {
        super(context,file.getAbsolutePath(),null,2);
        setWriteAheadLoggingEnabled(true);
    }

    /** Only the serial coordinator calls this outside inbox transactions. */
    boolean compactFreedPages() {
        if(!new File(getDatabaseName()).exists())return false;
        try {
            return io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy.compactIfNeeded(getWritableDatabase());
        } catch(android.database.sqlite.SQLiteException failure) {
            android.util.Log.w("TIARCA-Lua","Inbox compaction deferred; pages remain reusable",failure);
            return false;
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inbox(id INTEGER PRIMARY KEY AUTOINCREMENT,session TEXT NOT NULL,"
                +"script TEXT NOT NULL,hash TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"nick TEXT NOT NULL,text TEXT NOT NULL,source TEXT NOT NULL,at INTEGER NOT NULL,"
                +"generation INTEGER NOT NULL,policy INTEGER NOT NULL,sender TEXT NOT NULL,"
                +"anchor TEXT NOT NULL DEFAULT '',membership INTEGER NOT NULL DEFAULT 0,"
                +"received INTEGER NOT NULL DEFAULT 0,UNIQUE(script,source))");
        db.execSQL("CREATE INDEX inbox_script ON inbox(script,id)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion==1&&newVersion==2) {
            db.execSQL("ALTER TABLE inbox ADD COLUMN anchor TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE inbox ADD COLUMN membership INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE inbox ADD COLUMN received INTEGER NOT NULL DEFAULT 0");
            db.execSQL("DROP INDEX IF EXISTS inbox_age");
        } else throw new IllegalStateException("Unsupported AutoMod inbox schema");
    }
    int beginSession(String session,java.util.List<LuaScriptStore.Script> scripts) {
        java.util.ArrayList<String> args=new java.util.ArrayList<>();
        args.add(session);
        String where="session<>?";
        for(LuaScriptStore.Script script:scripts)if(LuaScriptDispatcher.passiveInbox(script)){
            where+=" AND NOT(session='' AND script=? AND hash=?)";
            args.add(script.id);args.add(script.sha256);
        }
        return getWritableDatabase().delete("inbox",where,args.toArray(new String[0]));
    }
    long add(String session,String script,String hash,String server,String channel,String nick,
             String text,String source,long at,long generation,int policy,String[] sender,
             String anchor,long membership,long receivedNanos) {
        ContentValues v=new ContentValues();
        v.put("session",session);v.put("script",script);v.put("hash",hash);v.put("server",server);
        v.put("channel",channel);v.put("nick",nick);v.put("text",text);v.put("source",source);
        v.put("at",at);v.put("generation",generation);v.put("policy",policy);
        JSONArray array=new JSONArray();
        if(sender!=null)for(String field:sender)array.put(field==null?"":field);
        v.put("sender",array.toString());
        v.put("anchor",anchor);v.put("membership",membership);v.put("received",receivedNanos);
        SQLiteDatabase db=getWritableDatabase();
        long id=db.insertWithOnConflict("inbox",null,v,SQLiteDatabase.CONFLICT_IGNORE);
        if(id>=0)return id;
        try(Cursor c=db.rawQuery("SELECT id FROM inbox WHERE script=? AND source=?",
                new String[]{script,source})){
            if(c.moveToFirst())return -c.getLong(0);
        }
        throw new android.database.sqlite.SQLiteException("Inbox insert not committed");
    }
    long last(String script) {
        return android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT coalesce(max(id),0) FROM inbox WHERE script=?",new String[]{script});
    }
    Row next(String script,long after,long through) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,at,generation,policy,script,hash,server,channel,nick,text,source,session,sender,anchor,membership,received"
                +" FROM inbox WHERE script=? AND id>? AND id<=? ORDER BY id LIMIT 1",
                new String[]{script,Long.toString(after),Long.toString(through)})) {
            return c.moveToFirst()?new Row(c.getLong(0),c.getLong(1),c.getLong(2),c.getInt(3),c.getString(4),
                    c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getString(9),
                    c.getString(10),c.getString(11),c.getString(12),c.getString(13),c.getLong(14),c.getLong(15)):null;
        }
    }
    boolean remove(long id) {return getWritableDatabase().delete("inbox","id=?",new String[]{Long.toString(id)})!=0;}
    int invalidateScriptPolicy(String script,int policy) {
        return getWritableDatabase().delete("inbox","script=? AND policy<>?",
                new String[]{script,Integer.toString(policy)});
    }
    int clearRows() { return getWritableDatabase().delete("inbox",null,null); }
    int invalidateNetwork(String server,long generation) {
        return getWritableDatabase().delete("inbox","server=? AND generation<>?",new String[]{server,Long.toString(generation)});
    }
    int count() {
        return (int)android.database.DatabaseUtils.longForQuery(getReadableDatabase(),"SELECT count(*) FROM inbox",null);
    }
}
