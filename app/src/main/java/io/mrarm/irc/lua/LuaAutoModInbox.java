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
 * die without losing the host's queue. A new host process cannot reconstruct
 * transport-local membership evidence; its abandoned rows are counted, never replayed. */
final class LuaAutoModInbox extends SQLiteOpenHelper {
    static final class Ref {
        final long id;
        final String script,server,source;
        Ref(long id,String script,String server,String source) {
            this.id=id;this.script=script;this.server=server;this.source=source;
        }
    }

    static final class Row {
        final long id,at,generation,membership,receivedNanos;
        final int policy;
        final String script,hash,server,channel,nick,text,source,session,anchor;
        final String[] sender;
        Row(long id,long at,long generation,int policy,String script,String hash,
            String server,String channel,String nick,String text,String source,String session,String[] sender,
            String anchor,long membership,long receivedNanos) {
            this.id=id;this.at=at;this.generation=generation;this.policy=policy;
            this.script=script;this.hash=hash;this.server=server;this.channel=channel;
            this.nick=nick;this.text=text;this.source=source;this.session=session;this.sender=sender;
            this.anchor=anchor;this.membership=membership;this.receivedNanos=receivedNanos;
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
    int beginSession(String session) {
        return getWritableDatabase().delete("inbox","session<>?",new String[]{session});
    }
    long add(String session,String script,String hash,String server,String channel,String nick,
             String text,String source,long at,long generation,int policy,String[] sender) {
        return add(session,script,hash,server,channel,nick,text,source,at,generation,policy,sender,"",0,0);
    }
    long add(String session,String script,String hash,String server,String channel,String nick,
             String text,String source,long at,long generation,int policy,String[] sender,
             String anchor,long membership,long receivedNanos) {
        ContentValues v=new ContentValues();
        v.put("session",session);v.put("script",script);v.put("hash",hash);v.put("server",server);
        v.put("channel",channel);v.put("nick",nick);v.put("text",text);v.put("source",source);
        v.put("at",at);v.put("generation",generation);v.put("policy",policy);
        JSONArray array=new JSONArray();
        for(String field:sender)array.put(field==null?"":field);
        v.put("sender",array.toString());
        v.put("anchor",anchor);v.put("membership",membership);v.put("received",receivedNanos);
        return getWritableDatabase().insertOrThrow("inbox",null,v);
    }
    long last(String script) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT coalesce(max(id),0) FROM inbox WHERE script=?",
                new String[]{script})) {c.moveToFirst();return c.getLong(0);}
    }
    Ref next(String script,long after) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,script,server,source FROM inbox"
                +" WHERE script=? AND id>? ORDER BY id LIMIT 1",new String[]{script,Long.toString(after)})) {
            return c.moveToFirst()?new Ref(c.getLong(0),c.getString(1),c.getString(2),c.getString(3)):null;
        }
    }
    Row read(long id) throws IOException {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT id,at,generation,policy,script,hash,server,channel,nick,text,source,session,sender,anchor,membership,received"
                +" FROM inbox WHERE id=?",new String[]{Long.toString(id)})) {
            if(!c.moveToFirst())return null;
            try {
                JSONArray a=new JSONArray(c.getString(12));
                if(a.length()!=LuaArchiveIdentity.CAPTURE_FIELDS)throw new JSONException("Invalid capture");
                String[] sender=new String[a.length()];
                for(int i=0;i<sender.length;i++)sender[i]=a.getString(i);
                return new Row(c.getLong(0),c.getLong(1),c.getLong(2),c.getInt(3),c.getString(4),
                        c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getString(9),
                        c.getString(10),c.getString(11),sender,c.getString(13),c.getLong(14),c.getLong(15));
            } catch(JSONException invalid) {throw new IOException("Invalid AutoMod inbox row",invalid);}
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
        try(Cursor c=getReadableDatabase().rawQuery("SELECT count(*) FROM inbox",null)) {c.moveToFirst();return c.getInt(0);}
    }
}
