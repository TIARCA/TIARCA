package io.mrarm.irc.lua;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Compact, timestamped statistics, separate from moderation evidence and settings. */
final class LuaAutoModStatsStorage {
    private static final int MAGIC=0x41535431;
    static final String[] TABLES={"stats_buckets","stats_coverage","stats_invalid"};
    private LuaAutoModStatsStorage() {}

    static void create(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE stats_coverage(script TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"first INTEGER NOT NULL,cut INTEGER NOT NULL,PRIMARY KEY(script,server,channel)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE stats_buckets(script TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"at INTEGER NOT NULL,kind INTEGER NOT NULL CHECK(kind BETWEEN 1 AND 7),n INTEGER NOT NULL,"
                +"PRIMARY KEY(script,server,channel,at,kind)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX stats_expiry ON stats_buckets(at)");
        db.execSQL("CREATE TABLE stats_invalid(script TEXT NOT NULL,k TEXT NOT NULL,v TEXT NOT NULL,"
                +"PRIMARY KEY(script,k)) WITHOUT ROWID");
    }
    private static String num(long n){return Long.toString(n);}
    private static void coverage(SQLiteDatabase db,String script,String server,String channel,long first,long cut) {
        db.execSQL("INSERT OR IGNORE INTO stats_coverage VALUES(?,?,?,?,?)",new Object[]{script,server,channel,first,cut});
        db.execSQL("UPDATE stats_coverage SET first=MIN(first,?),cut=MAX(cut,?) WHERE script=? AND server=? AND channel=?",
                new Object[]{first,cut,script,server,channel});
    }
    private static void bucket(SQLiteDatabase db,String script,String server,String channel,long at,int kind,long n) {
        db.execSQL("INSERT OR IGNORE INTO stats_buckets VALUES(?,?,?,?,?,0)",new Object[]{script,server,channel,at,kind});
        db.execSQL("UPDATE stats_buckets SET n=n+? WHERE script=? AND server=? AND channel=? AND at=? AND kind=?",
                new Object[]{n,script,server,channel,at,kind});
    }
    static void record(SQLiteDatabase db,String script,String server,String channel,long at,int kind) throws IOException {
        if(at<=0||!LuaAutoModStats.scope(channel)||kind<1||kind>7)throw new IOException("Invalid statistic scope");
        coverage(db,script,server,channel,at,0);
        bucket(db,script,server,channel,at,kind,1);
    }

    /** In one transaction, retire the old three capped shards. Preserve malformed raw
     * shards separately so a damaged statistic cannot disable live moderation. */
    static void migrate(SQLiteDatabase db,String script) {
        List<String[]> shards=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT k,v FROM settings WHERE script=? AND k IN ('v4.stat0','v4.stat1','v4.stat2')",
                new String[]{script})) {
            while(c.moveToNext())shards.add(new String[]{c.getString(0),c.getString(1)});
        }
        if(shards.isEmpty())return;
        db.beginTransaction();
        try {
            for(String[] shard:shards) {
                try {
                    List<LuaAutoModStats.Legacy> rows=LuaAutoModStats.legacy(shard[1]);
                    for(LuaAutoModStats.Legacy row:rows) {
                        coverage(db,script,row.server,row.channel,row.first,row.cut);
                        for(LuaAutoModStats.Bucket b:row.buckets)bucket(db,script,row.server,row.channel,b.at,b.kind,b.count);
                    }
                } catch(IOException invalid) {
                    ContentValues v=new ContentValues();
                    v.put("script",script);v.put("k",shard[0]);v.put("v",shard[1]);
                    db.insertWithOnConflict("stats_invalid",null,v,SQLiteDatabase.CONFLICT_REPLACE);
                }
                db.delete("settings","script=? AND k=?",new String[]{script,shard[0]});
            }
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    /** Keep precise rolling 30-day periods; older events contribute only to all-time totals. */
    static void prune(SQLiteDatabase db,long now) {
        long cutoff=now-LuaAutoModStats.RETENTION;
        if(cutoff<=0)return;
        // These grouped rows are materialized by SQLite before the writes; no Lua shard or event list.
        try(Cursor c=db.rawQuery("SELECT script,server,channel,kind,SUM(n),MAX(at) FROM stats_buckets"
                +" WHERE at>0 AND at<? GROUP BY script,server,channel,kind",new String[]{num(cutoff)})) {
            while(c.moveToNext()) {
                String script=c.getString(0),server=c.getString(1),channel=c.getString(2);
                bucket(db,script,server,channel,0,c.getInt(3),c.getLong(4));
                db.execSQL("UPDATE stats_coverage SET cut=MAX(cut,?) WHERE script=? AND server=? AND channel=?",
                        new Object[]{c.getLong(5),script,server,channel});
            }
        }
        db.delete("stats_buckets","at>0 AND at<?",new String[]{num(cutoff)});
    }

    static String report(SQLiteDatabase db,String script,String server,LuaAutoModStats.Request request) {
        LuaAutoModStats.Summary result=new LuaAutoModStats.Summary(request);
        if(request.error!=null)return result.render();
        List<String> args=new ArrayList<>();
        args.add(script);args.add(server);
        String where="script=? AND server=?";
        if(request.channel!=null){where+=" AND channel=?";args.add(request.channel);}
        try(Cursor c=db.rawQuery("SELECT MIN(first),MAX(cut) FROM stats_coverage WHERE "+where,args.toArray(new String[0]))) {
            if(c.moveToFirst()&&!c.isNull(0))result.coverage(c.getLong(0),c.getLong(1));
        }
        if(!request.all()) {
            where+=" AND at>0 AND at>=? AND at<?";
            args.add(num(request.from));args.add(num(request.to));
        }
        try(Cursor c=db.rawQuery("SELECT kind,SUM(n) FROM stats_buckets WHERE "+where+" GROUP BY kind",args.toArray(new String[0]))) {
            while(c.moveToNext())result.add(c.getInt(0),c.getLong(1));
        }
        try(Cursor c=db.rawQuery("SELECT 1 FROM stats_invalid WHERE script=? LIMIT 1",new String[]{script})) {
            result.invalid=c.moveToFirst();
        }
        return result.render();
    }

    /** Portable data contains no nicknames, identities, or messages. Stream rows, never a capped JSON shard. */
    static void write(SQLiteDatabase db,String script,OutputStream output) throws IOException {
        DataOutputStream out=new DataOutputStream(output);
        out.writeInt(MAGIC);
        try(Cursor c=db.rawQuery("SELECT server,channel,first,cut FROM stats_coverage WHERE script=? ORDER BY server,channel",new String[]{script})) {
            while(c.moveToNext()) {
                out.writeByte(1);out.writeUTF(c.getString(0));out.writeUTF(c.getString(1));
                out.writeLong(c.getLong(2));out.writeLong(c.getLong(3));
            }
        }
        try(Cursor c=db.rawQuery("SELECT server,channel,at,kind,n FROM stats_buckets WHERE script=? ORDER BY server,channel,at,kind",new String[]{script})) {
            while(c.moveToNext()) {
                out.writeByte(2);out.writeUTF(c.getString(0));out.writeUTF(c.getString(1));
                out.writeLong(c.getLong(2));out.writeByte(c.getInt(3));out.writeLong(c.getLong(4));
            }
        }
        try(Cursor c=db.rawQuery("SELECT k,v FROM stats_invalid WHERE script=? ORDER BY k",new String[]{script})) {
            while(c.moveToNext()){out.writeByte(3);out.writeUTF(c.getString(0));out.writeUTF(c.getString(1));}
        }
        out.writeByte(0);out.flush();
    }

    /** A null database is a streaming validation pass before destructive backup restore. */
    static void read(SQLiteDatabase db,String script,InputStream input) throws IOException {
        DataInputStream in=new DataInputStream(input);
        if(in.readInt()!=MAGIC)throw new IOException("Invalid AutoMod statistics backup");
        for(;;) {
            int type=in.readUnsignedByte();
            if(type==0) {
                if(in.read()!=-1)throw new IOException("Trailing AutoMod statistics data");
                return;
            }
            if(type==3) {
                String key=in.readUTF(),value=in.readUTF();
                if(!LuaAutoModStats.legacyKey(key)||!LuaScriptStorage.validValue(value))
                    throw new IOException("Invalid legacy statistic backup");
                if(db!=null)db.execSQL("INSERT OR REPLACE INTO stats_invalid VALUES(?,?,?)",new Object[]{script,key,value});
                continue;
            }
            if(type!=1&&type!=2)throw new IOException("Invalid statistic backup row");
            String server=in.readUTF(),channel=in.readUTF();
            if(!LuaScriptStorage.validId(server)||!LuaAutoModStats.scope(channel))
                throw new IOException("Invalid statistic backup scope");
            long at=in.readLong();
            if(type==1) {
                long cut=in.readLong();
                if(at<=0||cut<0)throw new IOException("Invalid statistic coverage");
                if(db!=null)coverage(db,script,server,channel,at,cut);
            } else {
                int kind=in.readUnsignedByte();long n=in.readLong();
                if(at<0||kind<1||kind>7||n<=0)throw new IOException("Invalid statistic bucket");
                if(db!=null)bucket(db,script,server,channel,at,kind,n);
            }
        }
    }
}
