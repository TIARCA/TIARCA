package io.mrarm.irc.lua;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * AutoMod's durable state, isolated by installed script UUID. Infraction rows
 * are never serialized as a complete shard or loaded into the Lua VM. The
 * existing shard format is only an event-scoped projection for the rule script.
 * Configuration/statistics and an infraction commit in the same SQL transaction.
 */
final class LuaAutoModStorage extends SQLiteOpenHelper {
    private static final long TTL = 86400L;
    private final File file;
    private final LuaScriptStorage legacy;
    private final Map<String, Projection> pending = new HashMap<>();

    LuaAutoModStorage(Context context, File directory, LuaScriptStorage legacy) {
        super(context, new File(directory,"automod.sqlite").getAbsolutePath(), null, 1);
        this.file = new File(directory,"automod.sqlite");
        this.legacy = legacy;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE migrated(script TEXT PRIMARY KEY) WITHOUT ROWID");
        db.execSQL("CREATE TABLE settings(script TEXT NOT NULL,k TEXT NOT NULL,v TEXT NOT NULL,PRIMARY KEY(script,k)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE infractions(script TEXT NOT NULL,server TEXT NOT NULL,instance TEXT NOT NULL,node INTEGER NOT NULL,"
                +"level INTEGER NOT NULL CHECK(level BETWEEN 1 AND 5),at INTEGER NOT NULL,epoch INTEGER NOT NULL,"
                +"PRIMARY KEY(script,server,instance,node)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX infraction_expiry ON infractions(at)");
    }

    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        throw new IllegalStateException("Unsupported AutoMod database schema");
    }

    private static boolean shardKey(String key) {
        return key != null && key.matches("v4\\.s(?:0[0-9]|1[0-9])");
    }
    private static boolean obsolete(String key) { return key.matches("v4\\.g[0-5]"); }

    private static final class Row {
        final String server,instance;
        final long node,at,epoch;
        final int level;
        Row(String server,String instance,long node,int level,long at,long epoch) {
            this.server=server;this.instance=instance;this.node=node;
            this.level=level;this.at=at;this.epoch=epoch;
        }
        String key() { return server+"/n:"+instance+":"+node; }
        String wire() { return key()+"\t"+level+"\t"+at+"\t"+epoch; }
        String shard() {
            int n=0; for(char c:key().toCharArray())n=(n*33+c)%20;
            return String.format(Locale.ROOT,"v4.s%02d",n);
        }
        static Row parse(String line) throws IOException {
            String[] f=line.split("\\t",-1);
            if(f.length!=4)throw new IOException("Malformed AutoMod infraction");
            int sep=f[0].indexOf("/n:");
            if(sep<0)return null; // obsolete, non-native recognition row
            String server=f[0].substring(0,sep),tail=f[0].substring(sep+3);
            int colon=tail.lastIndexOf(':');
            if(colon<0)throw new IOException("Invalid native infraction key");
            String instance=tail.substring(0,colon);
            try {
                if(!LuaScriptStorage.validId(server)||!LuaScriptStorage.validId(instance))
                    throw new IllegalArgumentException();
                long node=Long.parseLong(tail.substring(colon+1)),at=Long.parseLong(f[2]),epoch=Long.parseLong(f[3]);
                int level=Integer.parseInt(f[1]);
                if(node<=0||at<0||epoch<=0||level<1||level>5)throw new IllegalArgumentException();
                return new Row(server,instance,node,level,at,epoch);
            } catch(IllegalArgumentException ex) { throw new IOException("Invalid native infraction",ex); }
        }
    }

    private static final class Projection {
        final LuaScriptStorage.Snapshot snapshot;
        final String server,instance;
        final long node,at,epoch;
        final Map<String,String> rows;
        Projection(LuaScriptStorage.Snapshot snapshot,String server,String instance,long node,long at,long epoch,
                   Map<String,String> rows) {
            this.snapshot=snapshot;this.server=server;this.instance=instance;this.node=node;
            this.at=at;this.epoch=epoch;this.rows=rows;
        }
    }

    private static void writeRow(SQLiteDatabase db,String script,Row row) {
        ContentValues v=new ContentValues();
        v.put("script",script);v.put("server",row.server);v.put("instance",row.instance);
        v.put("node",row.node);v.put("level",row.level);v.put("at",row.at);v.put("epoch",row.epoch);
        db.insertWithOnConflict("infractions",null,v,SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void writeSetting(SQLiteDatabase db,String script,String key,String value) {
        ContentValues v=new ContentValues();v.put("script",script);v.put("k",key);v.put("v",value);
        db.insertWithOnConflict("settings",null,v,SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static Map<String,String> settings(SQLiteDatabase db,String script) {
        Map<String,String> out=new LinkedHashMap<>();
        try(Cursor c=db.rawQuery("SELECT k,v FROM settings WHERE script=? ORDER BY k",new String[]{script})) {
            while(c.moveToNext())out.put(c.getString(0),c.getString(1));
        }
        return out;
    }

    /** Atomic, idempotent move from the previous local state file. */
    private SQLiteDatabase migrated(String script) throws IOException {
        if(!LuaScriptStorage.validId(script))throw new IOException("Invalid AutoMod script");
        SQLiteDatabase db=getWritableDatabase();
        boolean ready;
        try(Cursor c=db.rawQuery("SELECT 1 FROM migrated WHERE script=?",new String[]{script})) {
            ready=c.moveToFirst();
        }
        if(!ready) {
            Map<String,String> previous=legacy.read(script);
            db.beginTransaction();
            try {
                for(Map.Entry<String,String> e:previous.entrySet()) {
                    if(shardKey(e.getKey())) {
                        for(String line:e.getValue().split("\n")) {
                            Row row=Row.parse(line);
                            if(row==null)continue;
                            if(!row.shard().equals(e.getKey()))throw new IOException("Invalid infraction shard");
                            writeRow(db,script,row);
                        }
                    } else if(!obsolete(e.getKey())) writeSetting(db,script,e.getKey(),e.getValue());
                }
                db.execSQL("INSERT INTO migrated(script) VALUES(?)",new Object[]{script});
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
        // If process death occurred after the SQL commit, the marker prevents reimport.
        legacy.delete(script);
        return db;
    }

    private static long epoch(Map<String,String> values,String server) throws IOException {
        String cfg=values.get("v4.cfg");
        if(cfg==null)return 1;
        for(String line:cfg.split("\n")) {
            String[] f=line.split("\\t",-1);
            if(!server.equals(f[0]))continue;
            try {
                long n=Long.parseLong(f[9]);
                if(n<=0)throw new IllegalArgumentException();
                return n;
            } catch(IllegalArgumentException|IndexOutOfBoundsException invalid) {
                throw new IOException("Invalid AutoMod epoch",invalid);
            }
        }
        return 1;
    }

    private static Row best(SQLiteDatabase db,String script,String server,String instance,
                            String ids,long at,long epoch) throws IOException {
        Row best=null;
        // A primary-key lookup for each verified native node. No full history scan.
        for(String s:ids.split(",")) {
            long node;
            try { node=Long.parseLong(s); }catch(NumberFormatException e){throw new IOException("Invalid identity node",e);}
            if(node<=0)throw new IOException("Invalid identity node");
            try(Cursor c=db.rawQuery("SELECT level,at FROM infractions WHERE script=? AND server=? AND instance=? AND node=? AND epoch=? AND at>? AND at<=?",
                    new String[]{script,server,instance,s,Long.toString(epoch),Long.toString(at-TTL),Long.toString(at)})) {
                if(c.moveToFirst()) {
                    Row row=new Row(server,instance,node,c.getInt(0),c.getLong(1),epoch);
                    if(best==null||row.level>best.level||(row.level==best.level&&row.at>best.at))best=row;
                }
            }
        }
        return best;
    }

    synchronized LuaScriptStorage.Snapshot snapshot(String script,String server,String wire,long at,boolean timer) throws IOException {
        try {
            SQLiteDatabase db=migrated(script);
            if(timer)db.delete("infractions","at<=?",new String[]{Long.toString(at-TTL)});
            Map<String,String> values=settings(db,script);
            long currentEpoch=epoch(values,server),node=0;
            String instance="";
            Map<String,String> projected=new HashMap<>();
            if(wire!=null) {
                String[] f=wire.split("\\|",-1);
                if(f.length==7&&"native".equals(f[0])&&LuaScriptStorage.validId(f[3])&&!"0".equals(f[4])) {
                    instance=f[3];node=Long.parseLong(f[4]);
                    Row row=best(db,script,server,instance,f[6],at,currentEpoch);
                    if(row!=null) {
                        values.put(row.shard(),row.wire());
                        projected.put(row.key(),row.wire());
                    }
                }
            }
            LuaScriptStorage.checkTotal(values);
            LuaScriptStorage.Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,server,instance,node,at,currentEpoch,projected));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot read AutoMod database",failure);}
    }

    synchronized boolean commit(String script,long revision,List<String> actions) throws IOException {
        Projection p=pending.remove(script);
        if(p==null||p.snapshot.version!=revision)throw new IOException("Stale AutoMod storage revision");
        if(actions==null||actions.size()%3!=0||actions.size()>LuaDiagnosticService.MAX_ACTIONS*3)
            throw new IOException("Invalid AutoMod storage transaction");
        try {
            SQLiteDatabase db=migrated(script);
            db.beginTransaction();
            try {
                Map<String,String> values=settings(db,script);
                boolean changed=false;
                for(int i=0;i<actions.size();i+=3) {
                    String op=actions.get(i),key=actions.get(i+1),value=actions.get(i+2);
                    if(!"store".equals(op)&&!"erase".equals(op))continue;
                    if(!LuaScriptStorage.validKey(key))throw new IOException("Invalid AutoMod storage key");
                    if("store".equals(op)&&!LuaScriptStorage.validValue(value))throw new IOException("Invalid AutoMod storage value");
                    if("erase".equals(op)&&!"1".equals(value))throw new IOException("Invalid AutoMod erase value");
                    if(shardKey(key)) {
                        // Only the current verified sender can acquire a new infraction.
                        // A projected historical row is read-only unless it is that sender.
                        if("erase".equals(op)) {
                            if(!p.rows.isEmpty())throw new IOException("Cannot erase projected infractions");
                            continue;
                        }
                        boolean wrote=false;
                        for(String line:value.split("\n")) {
                            Row row=Row.parse(line);
                            if(row==null||!key.equals(row.shard()))throw new IOException("Invalid AutoMod infraction write");
                            if(Objects.equals(p.rows.get(row.key()),line))continue;
                            if(wrote||p.node<=0||row.node!=p.node||!p.server.equals(row.server)||
                                    !p.instance.equals(row.instance)||row.at!=p.at||row.epoch!=p.epoch)
                                throw new IOException("Infraction is not for the verified sender");
                            writeRow(db,script,row);wrote=true;changed=true;
                        }
                    } else if(!obsolete(key)) {
                        if("store".equals(op)) {
                            if(!Objects.equals(values.put(key,value),value)) {
                                writeSetting(db,script,key,value);changed=true;
                            }
                        } else if(values.remove(key)!=null) {
                            db.delete("settings","script=? AND k=?",new String[]{script,key});changed=true;
                        }
                    }
                    LuaScriptStorage.checkTotal(values);
                }
                db.setTransactionSuccessful();
                return changed;
            }finally{db.endTransaction();}
        }catch(RuntimeException failure){throw new IOException("Cannot commit AutoMod database",failure);}
    }

    /** Native node references are local, not portable with script backups. */
    synchronized Map<String,String> portable(String script) throws IOException {
        try{return settings(migrated(script),script);}
        catch(RuntimeException failure){throw new IOException("Cannot export AutoMod settings",failure);}
    }

    synchronized void remove(String script) {
        pending.remove(script);
        if(!file.exists())return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            for(String table:new String[]{"infractions","settings","migrated"})
                db.delete(table,"script=?",new String[]{script});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    synchronized void clearAll() {
        pending.clear();
        if(!file.exists())return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            for(String table:new String[]{"infractions","settings","migrated"})db.delete(table,null,null);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
}
