package io.mrarm.irc.lua;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Native preference rows, independently scoped by installed script and network. */
final class LuaAutoModConfigStorage implements LuaAutoModConfig.Rows {
    static final String[] TABLES={"mod_config","mod_channels","mod_whitelist"};
    private static final int MAGIC=0x41434632;
    private final SQLiteDatabase db;
    private final String script;
    LuaAutoModConfigStorage(SQLiteDatabase db,String script){this.db=db;this.script=script;}

    static void create(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE mod_config(script TEXT NOT NULL,server TEXT NOT NULL,wire TEXT NOT NULL,"
                +"PRIMARY KEY(script,server)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE mod_channels(script TEXT NOT NULL,server TEXT NOT NULL,channel TEXT NOT NULL,"
                +"PRIMARY KEY(script,server,channel)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE mod_whitelist(script TEXT NOT NULL,server TEXT NOT NULL,account TEXT NOT NULL,nick TEXT NOT NULL,"
                +"PRIMARY KEY(script,server,account)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX mod_whitelist_nick ON mod_whitelist(script,nick)");
    }
    static void migrateAll(SQLiteDatabase db) throws IOException {
        try(Cursor c=db.rawQuery("SELECT script,k,v FROM settings WHERE k IN ('v4.cfg','v4.allow')",null)) {
            while(c.moveToNext()) {
                boolean cfg="v4.cfg".equals(c.getString(1));
                String value=c.getString(2);
                LuaAutoModConfig.migrate(new LuaAutoModConfigStorage(db,c.getString(0)),
                        cfg?value:null,cfg?null:value);
            }
        }
        db.delete("settings","k IN ('v4.cfg','v4.allow')",null);
    }

    static void normalizeAll(SQLiteDatabase db) throws IOException {
        // Stage rows before rewriting the wire; other preferences stay intact.
        List<String[]> rows=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT script,server,wire FROM mod_config",null)) {
            while(c.moveToNext())rows.add(new String[]{c.getString(0),c.getString(1),c.getString(2)});
        }
        for(String[] row:rows) {
            LuaAutoModConfig.Config cfg=LuaAutoModConfig.parse(row[2],false);
            if(!row[1].equals(cfg.server))throw new IOException("Foreign configuration");
            if(!row[2].equals(cfg.wire))db.execSQL("UPDATE mod_config SET wire=? WHERE script=? AND server=?",
                    new Object[]{cfg.wire,row[0],row[1]});
        }
    }

    // Preserve old effective defaults and materialize the former implicit exception.
    static void seedLegacy(SQLiteDatabase db,String script) {
        db.execSQL("INSERT OR IGNORE INTO mod_config SELECT script,server,server||? FROM "
                +"(SELECT script,server FROM mod_channels UNION SELECT script,server FROM mod_whitelist) WHERE script=coalesce(?,script)",
                new Object[]{"\t1\t1\t0\t0\t0\t0",script});
        db.execSQL("INSERT OR IGNORE INTO mod_whitelist SELECT script,server,'micaela','micaela' FROM mod_config WHERE script=coalesce(?,script)",
                new Object[]{script});
    }

    /** Three indexed reads; use the shared projection to initialize a new scope. */
    long projectEvent(java.util.Map<String,String> values,String server,String channel,String account)
            throws IOException {
        String selected=LuaAutoModConfig.lower(channel);
        boolean validChannel=LuaAutoModConfig.channel(selected),validAccount=LuaAutoModConfig.account(account);
        try(Cursor c=db.rawQuery("SELECT (SELECT wire FROM mod_config WHERE script=? AND server=?),"
                +"EXISTS(SELECT 1 FROM mod_channels WHERE script=? AND server=? AND channel=?),"
                +"EXISTS(SELECT 1 FROM mod_whitelist WHERE script=? AND server=? AND account=?)",
                new String[]{script,server,script,server,validChannel?selected:"",
                        script,server,validAccount?LuaAutoModConfig.lower(account):""})) {
            if(!c.moveToFirst())throw new IOException("Missing AutoMod preferences");
            if(!c.isNull(0)) {
                values.put(LuaAutoModConfig.CHANNEL,validChannel&&c.getInt(1)!=0?"1":"0");
                values.put(LuaAutoModConfig.EXEMPT,validAccount&&c.getInt(2)!=0?"1":"0");
                return LuaAutoModConfig.projectConfig(values,server,c.getString(0));
            }
        }
        return LuaAutoModConfig.project(this,values,server,channel,account,null);
    }

    boolean observationAllowed(String server,String channel) throws IOException {
        String selected=LuaAutoModConfig.lower(channel);
        try(Cursor c=db.rawQuery("SELECT (SELECT wire FROM mod_config WHERE script=? AND server=?),"
                +"EXISTS(SELECT 1 FROM mod_channels WHERE script=? AND server=? AND channel=?)",
                new String[]{script,server,script,server,selected})){
            if(!c.moveToFirst())throw new IOException("Missing AutoMod preferences");
            if(!c.isNull(0)){
                String[] f=c.getString(0).split("\\t",-1);
                return f.length!=7||("1".equals(f[1])&&("1".equals(f[3])||"1".equals(f[4]))&&c.getInt(1)!=0);
            }
        }
        String[] f=config(server).split("\\t",-1);
        return f.length!=7||("1".equals(f[1])&&("1".equals(f[3])||"1".equals(f[4]))&&channel(server,selected));
    }

    private String scalar(String sql,String...args) {
        try(Cursor c=db.rawQuery(sql,args)){return c.moveToFirst()?c.getString(0):null;}
    }
    @Override public String config(String server) throws IOException {
        String wire=scalar("SELECT wire FROM mod_config WHERE script=? AND server=?",script,server);
        if(wire!=null)return wire;
        if(!LuaAutoModConfig.server(server))throw new IOException("Invalid AutoMod network");
        db.beginTransaction();
        try {
            config(server,wire=LuaAutoModConfig.defaults(server));
            if(!allowed(server,"micaela"))allow(server,"micaela","micaela");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        return wire;
    }
    @Override public void config(String server,String wire) {
        db.execSQL("INSERT OR REPLACE INTO mod_config VALUES(?,?,?)",new Object[]{script,server,wire});
    }
    @Override public boolean channel(String server,String channel) {
        return scalar("SELECT 1 FROM mod_channels WHERE script=? AND server=? AND channel=?",script,server,channel)!=null;
    }
    @Override public long count(String server) {
        return Long.parseLong(scalar("SELECT count(*) FROM mod_channels WHERE script=? AND server=?",script,server));
    }
    @Override public String only(String server) {
        try(Cursor c=db.rawQuery("SELECT channel FROM mod_channels WHERE script=? AND server=? ORDER BY channel LIMIT 2",
                new String[]{script,server})) {
            if(!c.moveToFirst())return null;
            String first=c.getString(0);
            return c.moveToNext()?null:first;
        }
    }
    @Override public void channel(String server,String channel,boolean add) {
        if(add)db.execSQL("INSERT OR IGNORE INTO mod_channels VALUES(?,?,?)",new Object[]{script,server,channel});
        else db.delete("mod_channels","script=? AND server=? AND channel=?",new String[]{script,server,channel});
    }
    @Override public boolean allowed(String server,String account) {
        return scalar("SELECT 1 FROM mod_whitelist WHERE script=? AND server=? AND account=?",script,server,account)!=null;
    }
    @Override public void allow(String server,String account,String nick) {
        db.execSQL("INSERT OR REPLACE INTO mod_whitelist VALUES(?,?,?,?)",new Object[]{script,server,account,nick});
    }
    @Override public boolean hasNick(String nick) {
        return scalar("SELECT 1 FROM mod_whitelist WHERE script=? AND nick=? LIMIT 1",script,nick)!=null;
    }
    @Override public void dropNick(String nick) {
        db.delete("mod_whitelist","script=? AND nick=?",new String[]{script,nick});
    }
    @Override public String list(String server,boolean whitelist,long page) {
        LuaAutoModConfig.Page p=new LuaAutoModConfig.Page(page);
        String sql=whitelist?"SELECT nick,server,account FROM mod_whitelist WHERE script=? ORDER BY nick,server,account":
                "SELECT channel FROM mod_channels WHERE script=? AND server=? ORDER BY channel";
        try(Cursor c=db.rawQuery(sql,whitelist?new String[]{script}:new String[]{script,server})) {
            while(c.moveToNext()) {
                String row=whitelist?c.getString(0)+" ("+c.getString(1)+"|"+c.getString(2)+")":c.getString(0);
                if(!p.accept(row))break;
            }
        }
        return p.result(whitelist);
    }

    /** Streaming portable backup. No identity references or historical samples. */
    static void write(SQLiteDatabase db,String script,OutputStream output) throws IOException {
        DataOutputStream out=new DataOutputStream(output);
        out.writeInt(MAGIC);
        String[] queries={
            "SELECT server,wire FROM mod_config WHERE script=? ORDER BY server",
            "SELECT server,channel FROM mod_channels WHERE script=? ORDER BY server,channel",
            "SELECT server,account,nick FROM mod_whitelist WHERE script=? ORDER BY server,account"
        };
        for(int i=0;i<queries.length;i++)try(Cursor c=db.rawQuery(queries[i],new String[]{script})) {
            while(c.moveToNext()) {
                out.writeByte(i+1);
                for(int column=0;column<c.getColumnCount();column++)out.writeUTF(c.getString(column));
            }
        }
        out.writeByte(0);out.flush();
    }
    /** db==null validates the complete stream before destructive restore. */
    static void read(SQLiteDatabase db,String script,InputStream input) throws IOException {
        DataInputStream in=new DataInputStream(input);
        int magic=in.readInt();
        if(magic!=MAGIC&&magic!=0x41434631)throw new IOException("Invalid AutoMod configuration backup");
        LuaAutoModConfigStorage rows=db==null?null:new LuaAutoModConfigStorage(db,script);
        int last=0;
        for(;;) {
            int kind=in.readUnsignedByte();
            if(kind==0)break;
            if(kind<last||kind>3)throw new IOException("Invalid AutoMod configuration record");
            last=kind;
            String server=in.readUTF(),value=in.readUTF();
            if(!LuaAutoModConfig.server(server))throw new IOException("Invalid AutoMod network");
            if(kind==1) {
                LuaAutoModConfig.Config cfg=LuaAutoModConfig.parse(value,false);
                if(!server.equals(cfg.server))throw new IOException("Invalid AutoMod config scope");
                if(rows!=null)rows.config(server,cfg.wire);
            } else if(kind==2) {
                if(!LuaAutoModConfig.channel(value))throw new IOException("Invalid AutoMod channel backup");
                if(rows!=null)rows.channel(server,LuaAutoModConfig.lower(value),true);
            } else {
                String nick=in.readUTF();
                if(!LuaAutoModConfig.account(value)||!LuaAutoModConfig.nick(nick))
                    throw new IOException("Invalid AutoMod whitelist backup");
                if(rows!=null)rows.allow(server,LuaAutoModConfig.lower(value),LuaAutoModConfig.lower(nick));
            }
        }
        if(in.read()!=-1)throw new IOException("Trailing AutoMod configuration backup data");
        if(rows!=null&&magic!=MAGIC)seedLegacy(db,script);
    }
}
