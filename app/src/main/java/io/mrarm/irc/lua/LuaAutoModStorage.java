package io.mrarm.irc.lua;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * AutoMod's durable state, isolated by installed script UUID. Infraction rows
 * stay in SQLite. Lua receives only the strongest level and its timestamp;
 * the host binds a write to the verified sender, scope, epoch and event time.
 * Configuration/statistics and an infraction commit in the same SQL transaction.
 */
final class LuaAutoModStorage extends SQLiteOpenHelper {
    private static final long TTL = 86400L;
    static final String INFRACTION="v4.infraction", RECORD_INFRACTION="v4.infraction.record";
    private final File file;
    private final Context context;
    private final LuaScriptStorage legacy;
    private final Map<String, Projection> pending = new HashMap<>();
    private long lastStatsPrune;
    private final java.util.Set<String> statsMigrated=new java.util.HashSet<>();

    LuaAutoModStorage(Context context, File directory, LuaScriptStorage legacy) {
        super(context, new File(directory,"automod.sqlite").getAbsolutePath(), null, 7);
        this.file = new File(directory,"automod.sqlite");
        this.context = context.getApplicationContext();
        this.legacy = legacy;
    }

    /** Idle coordinator maintenance; do not create an unused database. */
    synchronized boolean compactFreedPages() {
        if(!file.exists())return false;
        try {
            return io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy.compactIfNeeded(getWritableDatabase());
        } catch(android.database.sqlite.SQLiteException failure) {
            android.util.Log.w("TIARCA-Lua","AutoMod compaction deferred; pages remain reusable",failure);
            return false;
        }
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE migrated(script TEXT PRIMARY KEY) WITHOUT ROWID");
        db.execSQL("CREATE TABLE settings(script TEXT NOT NULL,k TEXT NOT NULL,v TEXT NOT NULL,PRIMARY KEY(script,k)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE infractions(script TEXT NOT NULL,server TEXT NOT NULL,instance TEXT NOT NULL,node INTEGER NOT NULL,"
                +"level INTEGER NOT NULL CHECK(level BETWEEN 1 AND 5),at INTEGER NOT NULL,epoch INTEGER NOT NULL,"
                +"PRIMARY KEY(script,server,instance,node)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX infraction_expiry ON infractions(at)");
        createSamples(db);
        createWatchdogs(db);
        LuaAutoModStatsStorage.create(db);
        createInboxAcks(db);
        createWatchReferences(db);
        LuaAutoModConfigStorage.create(db);
    }

    private static void createInboxAcks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inbox_acks(script TEXT NOT NULL,source TEXT NOT NULL,PRIMARY KEY(script,source)) WITHOUT ROWID");
    }

    private static void createSamples(SQLiteDatabase db) {
        // Keep the three UUIDs and the node/epoch only once per owner, not
        // in every observation and index entry.
        db.execSQL("CREATE TABLE sample_owners(id INTEGER PRIMARY KEY,script TEXT NOT NULL,server TEXT NOT NULL,"
                +"instance TEXT NOT NULL,node INTEGER NOT NULL,epoch INTEGER NOT NULL,"
                +"UNIQUE(script,server,instance,node,epoch))");
        db.execSQL("CREATE TABLE samples(id INTEGER PRIMARY KEY,owner INTEGER NOT NULL REFERENCES sample_owners(id) ON DELETE CASCADE,"
                +"at INTEGER NOT NULL,channel TEXT NOT NULL,slow INTEGER NOT NULL,exact_hash INTEGER NOT NULL,ad_hash INTEGER NOT NULL,"
                +"flags INTEGER NOT NULL,family INTEGER NOT NULL,form INTEGER NOT NULL,c_talk INTEGER NOT NULL,"
                +"b_report INTEGER NOT NULL,c_report INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX samples_scope ON samples(owner,at)");
        db.execSQL("CREATE INDEX samples_expiry ON samples(at)");
    }

    private static void createWatchdogs(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE watchdogs(id INTEGER PRIMARY KEY,script TEXT NOT NULL,server TEXT NOT NULL,"
                +"instance TEXT NOT NULL,node INTEGER NOT NULL,epoch INTEGER NOT NULL,channel TEXT NOT NULL,"
                +"at INTEGER NOT NULL,revision TEXT NOT NULL,members TEXT NOT NULL,state TEXT NOT NULL,"
                +"UNIQUE(script,server,instance,node,epoch,channel))");
        db.execSQL("CREATE INDEX watchdog_expiry ON watchdogs(at)");
    }

    private static void createWatchReferences(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE watch_refs(id INTEGER PRIMARY KEY AUTOINCREMENT,owner INTEGER NOT NULL REFERENCES watchdogs(id) ON DELETE CASCADE,"
                +"kind TEXT NOT NULL,k TEXT NOT NULL,at INTEGER NOT NULL,expiry INTEGER NOT NULL,payload TEXT NOT NULL,"
                +"UNIQUE(owner,kind,k))");
        db.execSQL("CREATE INDEX watch_ref_expiry ON watch_refs(expiry)");
        db.execSQL("CREATE INDEX watch_ref_scope ON watch_refs(owner,kind,expiry)");
    }

    private static void insertReference(SQLiteDatabase db,long owner,LuaAutoModWatch.Ref ref) {
        // Replace a group with its new observation order, without touching unrelated groups.
        db.delete("watch_refs","owner=? AND kind=? AND k=?",
                new String[]{Long.toString(owner),ref.kind,ref.diskKey()});
        ContentValues v=new ContentValues();
        v.put("owner",owner);v.put("kind",ref.kind);v.put("k",ref.diskKey());
        v.put("at",ref.at);v.put("expiry",ref.expiryAnchor());v.put("payload",ref.hex);
        db.insertOrThrow("watch_refs",null,v);
    }

    private static void migrateWatchReferences(SQLiteDatabase db) {
        // Old JSON holds at most eleven groups. Process one owner at a time.
        long after=0;
        for(;;) {
            long owner;String state;
            try(Cursor c=db.rawQuery("SELECT id,state FROM watchdogs WHERE id>? ORDER BY id LIMIT 1",
                    new String[]{Long.toString(after)})) {
                if(!c.moveToFirst())return;
                owner=c.getLong(0);state=c.getString(1);
            }
            try {
                org.json.JSONObject raw=new org.json.JSONObject(state);
                // Old list index 1 is newest. Insert oldest first to preserve ordering.
                for(String kind:new String[]{"a","b"})for(int i=6;i>=1;i--) {
                    String k="v4.watch."+kind+i;
                    if(raw.has(k)) {
                        insertReference(db,owner,new LuaAutoModWatch.Ref(0,kind,raw.getString(k)));
                        raw.remove(k);
                    }
                }
                ContentValues v=new ContentValues();v.put("state",raw.toString());
                db.update("watchdogs",v,"id=?",new String[]{Long.toString(owner)});
            } catch(org.json.JSONException|IOException failure) {
                throw new IllegalStateException("Cannot migrate watchdog references",failure);
            }
            after=owner;
        }
    }

    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion<1||oldVersion>=newVersion||newVersion>7)
            throw new IllegalStateException("Unsupported AutoMod database schema");
        if(oldVersion<2&&newVersion>=2)createSamples(db);
        if(oldVersion<3&&newVersion>=3)createWatchdogs(db);
        if(oldVersion<4&&newVersion>=4)LuaAutoModStatsStorage.create(db);
        if(oldVersion<5&&newVersion>=5)createInboxAcks(db);
        if(oldVersion<6&&newVersion>=6){createWatchReferences(db);migrateWatchReferences(db);}
        if(oldVersion<7&&newVersion>=7) {
            LuaAutoModConfigStorage.create(db);
            try {LuaAutoModConfigStorage.migrateAll(db);}
            catch(IOException failure){throw new IllegalStateException("Cannot migrate AutoMod preferences",failure);}
        }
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
        String projection() { return level+","+at; }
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
        final List<Long> nodes;
        final LuaAutoModSamples.Summary sample;
        final LuaAutoModWatch.Projection watch;
        Projection(LuaScriptStorage.Snapshot snapshot,String server,String instance,long node,long at,long epoch,
                   List<Long> nodes,LuaAutoModSamples.Summary sample,LuaAutoModWatch.Projection watch) {
            this.snapshot=snapshot;this.server=server;this.instance=instance;this.node=node;
            this.at=at;this.epoch=epoch;this.nodes=nodes;this.sample=sample;this.watch=watch;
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
                    } else if(!obsolete(e.getKey())&&!LuaAutoModSamples.reserved(e.getKey())&&!LuaAutoModWatch.key(e.getKey())&&!LuaAutoModWatch.protocol(e.getKey())&&!LuaAutoModStats.reserved(e.getKey())&&
                            !INFRACTION.equals(e.getKey())&&!RECORD_INFRACTION.equals(e.getKey())&&
                            !LuaAutoModConfig.reserved(e.getKey()))
                        writeSetting(db,script,e.getKey(),e.getValue());
                }
                LuaAutoModConfigStorage.migrate(db,script);
                db.execSQL("INSERT INTO migrated(script) VALUES(?)",new Object[]{script});
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
        // If process death occurred after the SQL commit, the marker prevents reimport.
        legacy.deleteIfPresent(script);
        if(!statsMigrated.contains(script)) {
            LuaAutoModStatsStorage.migrate(db,script);
            statsMigrated.add(script);
        }
        return db;
    }


    private static Row best(SQLiteDatabase db,String script,String server,String instance,
                            Iterable<Long> ids,long at,long epoch) throws IOException {
        Row best=null;
        // Batch primary-key lookups; the batch size only bounds SQL parameters,
        // never the number of related nodes evaluated.
        List<String> batch=new ArrayList<>(250);
        for(Long node:ids) {
            if(node==null||node<=0)throw new IOException("Invalid identity node");
            batch.add(Long.toString(node));
            if(batch.size()==250) {
                best=better(best,bestBatch(db,script,server,instance,batch,at,epoch));
                batch.clear();
            }
        }
        if(!batch.isEmpty())best=better(best,bestBatch(db,script,server,instance,batch,at,epoch));
        return best;
    }

    private static Row better(Row a,Row b) {
        return b!=null&&(a==null||b.level>a.level||(b.level==a.level&&b.at>a.at))?b:a;
    }

    private static Row bestBatch(SQLiteDatabase db,String script,String server,String instance,
                                 List<String> nodes,long at,long epoch) {
        List<String> args=new ArrayList<>(6+nodes.size());
        java.util.Collections.addAll(args,script,server,instance,Long.toString(epoch),
                Long.toString(at-TTL),Long.toString(at));
        args.addAll(nodes);
        String marks=String.join(",",java.util.Collections.nCopies(nodes.size(),"?"));
        try(Cursor c=db.rawQuery("SELECT node,level,at FROM infractions WHERE script=? AND server=? AND instance=? AND epoch=? AND at>? AND at<=? AND node IN ("+marks+") ORDER BY level DESC,at DESC,node ASC LIMIT 1",
                args.toArray(new String[0]))) {
            return c.moveToFirst()?new Row(server,instance,c.getLong(0),c.getInt(1),c.getLong(2),epoch):null;
        }
    }

    synchronized LuaScriptStorage.Snapshot snapshot(String script,String server,String wire,long at,boolean timer) throws IOException {
        return snapshot(script,server,wire,at,timer,null);
    }

    synchronized LuaScriptStorage.Snapshot snapshot(String script,String server,String wire,long at,boolean timer,
                                                    String channel) throws IOException {
        return snapshot(script,server,wire,at,timer,channel,null);
    }

    synchronized LuaScriptStorage.Snapshot snapshot(String script,String server,String wire,long at,boolean timer,
                                                    String channel,String command) throws IOException {
        return snapshot(script,server,wire,at,timer,channel,command,null);
    }

    synchronized LuaScriptStorage.Snapshot snapshot(String script,String server,String wire,long at,boolean timer,
                                                    String channel,String command,String account) throws IOException {
        try {
            SQLiteDatabase db=migrated(script);
            if(timer) {
                // The timer is ordered with this script's inbox, not with
                // another script's backlog. Never prune its historical state.
                db.beginTransaction();
                try {
                    db.delete("infractions","script=? AND at<=?",new String[]{script,Long.toString(at-TTL)});
                    db.delete("watchdogs","script=? AND at<?",new String[]{script,Long.toString(at-LuaAutoModWatch.MAX_AGE)});
                    db.delete("watch_refs","expiry<? AND owner IN (SELECT id FROM watchdogs WHERE script=?)",
                            new String[]{Long.toString(at-LuaAutoModWatch.MAX_AGE),script});
                    db.delete("samples","at<? AND owner IN (SELECT id FROM sample_owners WHERE script=?)",
                            new String[]{Long.toString(at-LuaAutoModSamples.TTL),script});
                    db.execSQL("DELETE FROM sample_owners WHERE script=? AND NOT EXISTS (SELECT 1 FROM samples WHERE samples.owner=sample_owners.id)",new Object[]{script});
                    if(lastStatsPrune==0||at-lastStatsPrune>=86400||at<lastStatsPrune)
                        LuaAutoModStatsStorage.prune(db,at);
                    db.setTransactionSuccessful();
                } finally {db.endTransaction();}
                if(lastStatsPrune==0||at-lastStatsPrune>=86400||at<lastStatsPrune)lastStatsPrune=at;
            }
            Map<String,String> values=settings(db,script);
            LuaAutoModStats.Request stats=LuaAutoModStats.request(command,at);
            if(stats!=null)values.put(LuaAutoModStats.RESULT,LuaAutoModStatsStorage.report(db,script,server,stats));
            long currentEpoch=LuaAutoModConfig.project(new LuaAutoModConfigStorage(db,script),values,
                    server,channel,account,command),node=0;
            String instance="";
            List<Long> nodes=new ArrayList<>();
            LuaAutoModWatch.Projection watch=null;
            if(wire!=null) {
                String[] f=wire.split("\\|",-1);
                if(f.length==7&&"native".equals(f[0])&&LuaScriptStorage.validId(f[3])&&!"0".equals(f[4])) {
                    instance=f[3];node=Long.parseLong(f[4]);
                    for(String id:f[6].split(","))nodes.add(Long.parseLong(id));
                    boolean direct="4".equals(f[5]);
                    if(direct) {
                        List<Long> full=LuaArchiveIdentity.fullInfractionNodes(context,wire);
                        if(!full.isEmpty())nodes=full;
                    }
                    if(channel!=null&&!channel.isEmpty()&&nodes.contains(node)) {
                        watch=new LuaAutoModWatch.Projection(channel.toLowerCase(Locale.ROOT),f[1]+":"+f[2],nodes);
                        readWatchdogs(db,script,server,instance,currentEpoch,at,nodes,watch);
                        values.putAll(watch.values());
                    }
                    Row strongest=best(db,script,server,instance,nodes,at,currentEpoch);
                    values.put(INFRACTION,strongest==null?"0,0":strongest.projection());
                }
            }
            LuaScriptStorage.checkTotal(values);
            LuaScriptStorage.Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,server,instance,node,at,currentEpoch,nodes,null,watch));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot read AutoMod database",failure);}
    }

    /** First callback classifies the message; stream its verified component's
     * historical rows and send only fixed-size sufficient statistics back. */
    synchronized LuaScriptStorage.Snapshot prepareSamples(String script,long revision,String channel,
                                                            String description) throws IOException {
        Projection p=pending.get(script);
        if(p==null||p.snapshot.version!=revision||p.sample!=null||
                (p.watch!=null&&p.watch.selection!=null)||p.node<=0||
                !p.nodes.contains(p.node)||channel==null||channel.isEmpty())
            throw new IOException("Stale or unverified AutoMod sample request");
        try {
            SQLiteDatabase db=migrated(script);
            String slow=LuaAutoModWatch.slowDescription(description);
            LuaAutoModSamples.Summary summary=null;
            if(slow!=null) {
                LuaAutoModSamples.Description d=LuaAutoModSamples.Description.parse(slow,p.at);
                summary=new LuaAutoModSamples.Summary(d,p.at,channel.toLowerCase(Locale.ROOT));
                List<String> batch=new ArrayList<>(250);
                for(Long node:p.nodes) {
                    batch.add(Long.toString(node));
                    if(batch.size()==250) {
                        readSamples(db,script,p,batch,summary);batch.clear();
                    }
                }
                if(!batch.isEmpty())readSamples(db,script,p,batch,summary);
            }
            if(LuaAutoModWatch.combined(description)) {
                if(p.watch==null||p.watch.selection!=null||!p.watch.channel.equals(channel.toLowerCase(Locale.ROOT)))
                    throw new IOException("Missing verified watchdog scope");
                LuaAutoModWatch.Selection selection=p.watch.prepare(LuaAutoModWatch.Query.parse(description),p.at);
                if(!p.watch.reset&&!"n".equals(selection.query.kind)) {
                    String[] scope={Long.toString(p.watch.owner()),selection.query.kind,
                            Long.toString(p.at-selection.query.window),Long.toString(p.at)};
                    String sql="SELECT id,payload FROM watch_refs WHERE owner=? AND kind=? AND expiry>=? AND at<=?";
                    // B1 and exact A use the indexed group key. Only an A
                    // miss needs to stream the other eligible references.
                    String[] exact=Arrays.copyOf(scope,scope.length+1);
                    exact[scope.length]=selection.query.diskKey();
                    try(Cursor c=db.rawQuery(sql+" AND k=?",exact)) {
                        if(c.moveToFirst())selection.accept(new LuaAutoModWatch.Ref(c.getLong(0),selection.query.kind,c.getString(1)));
                    }
                    if("a".equals(selection.query.kind)&&selection.match==null) {
                        try(Cursor c=db.rawQuery(sql,scope)) {
                            while(c.moveToNext())selection.accept(new LuaAutoModWatch.Ref(c.getLong(0),selection.query.kind,c.getString(1)));
                        }
                    }
                }
            }
            Map<String,String> values=new LinkedHashMap<>();
            List<String> pairs=p.snapshot.pairs();
            for(int i=0;i<pairs.size();i+=2)values.put(pairs.get(i),pairs.get(i+1));
            if(summary!=null)values.put(LuaAutoModSamples.RESULT,summary.finish());
            if(p.watch!=null&&p.watch.selection!=null)values.putAll(p.watch.selection.values());
            LuaScriptStorage.checkTotal(values);
            LuaScriptStorage.Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,p.server,p.instance,p.node,p.at,p.epoch,
                    p.nodes,summary,p.watch));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot prepare AutoMod samples",failure);}
    }

    private static void readWatchdogs(SQLiteDatabase db,String script,String server,String instance,long epoch,
                                      long now,List<Long> nodes,LuaAutoModWatch.Projection watch) throws IOException {
        for(int i=0;i<nodes.size();i+=250) {
            List<Long> batch=nodes.subList(i,Math.min(i+250,nodes.size()));
            List<String> args=new ArrayList<>();
            java.util.Collections.addAll(args,script,server,instance,Long.toString(epoch),watch.channel);
            for(Long node:batch)args.add(Long.toString(node));
            String marks=String.join(",",java.util.Collections.nCopies(batch.size(),"?"));
            try(Cursor c=db.rawQuery("SELECT id,at,revision,members,state FROM watchdogs WHERE script=? AND server=? AND instance=? AND epoch=? AND channel=? AND node IN ("+marks+")",
                    args.toArray(new String[0]))) {
                while(c.moveToNext()) {
                    try {
                        java.util.Set<Long> members=new java.util.HashSet<>();
                        for(String member:c.getString(3).split(","))members.add(Long.parseLong(member));
                        org.json.JSONObject raw=new org.json.JSONObject(c.getString(4));
                        Map<String,String> state=new LinkedHashMap<>();
                        java.util.Iterator<String> keys=raw.keys();
                        while(keys.hasNext()){String key=keys.next();state.put(key,raw.getString(key));}
                        LuaAutoModWatch.validate(state,c.getLong(1),true);
                        watch.accept(new LuaAutoModWatch.State(c.getLong(0),c.getLong(1),c.getString(2),members,state),now);
                    }catch(org.json.JSONException|RuntimeException failure) {
                        throw new IOException("Malformed persisted watchdog",failure);
                    }
                }
            }
        }
    }

    private static void writeWatchdog(SQLiteDatabase db,String script,Projection p,Map<String,String> state,
                                      LuaAutoModWatch.Ref update) throws IOException {
        LuaAutoModWatch.validate(state,p.at,true);
        long owner=p.watch.owner();
        for(Long id:p.watch.oldIds)if(id!=owner)db.delete("watchdogs","id=?",new String[]{Long.toString(id)});
        if(owner!=0&&p.watch.reset)db.delete("watch_refs","owner=?",new String[]{Long.toString(owner)});
        ContentValues v=new ContentValues();
        v.put("script",script);v.put("server",p.server);v.put("instance",p.instance);
        v.put("epoch",p.epoch);v.put("node",p.node);v.put("channel",p.watch.channel);v.put("at",p.at);
        v.put("revision",p.watch.revision);
        List<String> members=new ArrayList<>();
        for(Long node:p.watch.members)members.add(Long.toString(node));
        java.util.Collections.sort(members);
        v.put("members",String.join(",",members));
        v.put("state",new org.json.JSONObject(state).toString());
        if(owner==0)owner=db.insertOrThrow("watchdogs",null,v);
        else db.update("watchdogs",v,"id=?",new String[]{Long.toString(owner)});
        if(update!=null) {
            if(p.watch.selection.match!=null)
                db.delete("watch_refs","owner=? AND id=?",new String[]{Long.toString(owner),Long.toString(p.watch.selection.match.id)});
            insertReference(db,owner,update);
        }
    }

    private static void readSamples(SQLiteDatabase db,String script,Projection p,
                                    List<String> nodes,LuaAutoModSamples.Summary summary) {
        List<String> args=new ArrayList<>(6+nodes.size());
        java.util.Collections.addAll(args,script,p.server,p.instance,Long.toString(p.epoch),
                Long.toString(p.at-LuaAutoModSamples.TTL),Long.toString(p.at));
        args.addAll(nodes);
        String marks=String.join(",",java.util.Collections.nCopies(nodes.size(),"?"));
        try(Cursor c=db.rawQuery("SELECT s.at,s.channel,s.slow,s.exact_hash,s.ad_hash,s.flags,s.family,s.form,s.c_talk,s.b_report,s.c_report "
                +"FROM sample_owners o JOIN samples s ON s.owner=o.id WHERE o.script=? AND o.server=? AND o.instance=? AND o.epoch=? AND s.at>=? AND s.at<=? AND o.node IN ("+marks+")",
                args.toArray(new String[0]))) {
            while(c.moveToNext())summary.accept(new LuaAutoModSamples.Row(c.getLong(0),c.getString(1),
                    c.getInt(2)!=0,c.getLong(3),c.getLong(4),c.getInt(5),c.getInt(6),c.getInt(7),
                    c.getInt(8)!=0,c.getInt(9)!=0,c.getInt(10)!=0));
        }
    }

    private static void writeSample(SQLiteDatabase db,String script,Projection p,LuaAutoModSamples.Row row) {
        if(!row.useful())return;
        db.execSQL("INSERT OR IGNORE INTO sample_owners(script,server,instance,node,epoch) VALUES(?,?,?,?,?)",
                new Object[]{script,p.server,p.instance,p.node,p.epoch});
        long owner;
        try(Cursor c=db.rawQuery("SELECT id FROM sample_owners WHERE script=? AND server=? AND instance=? AND node=? AND epoch=?",
                new String[]{script,p.server,p.instance,Long.toString(p.node),Long.toString(p.epoch)})) {
            if(!c.moveToFirst())throw new IllegalStateException("Missing AutoMod sample owner");
            owner=c.getLong(0);
        }
        ContentValues v=new ContentValues();
        v.put("owner",owner);v.put("at",row.at);v.put("channel",row.channel);
        v.put("slow",row.slow?1:0);v.put("exact_hash",row.exact);v.put("ad_hash",row.ad);
        v.put("flags",row.flags);v.put("family",row.family);v.put("form",row.form);
        v.put("c_talk",row.cTalk?1:0);v.put("b_report",row.bReport?1:0);v.put("c_report",row.cReport?1:0);
        db.insertOrThrow("samples",null,v);
    }

    synchronized boolean commit(String script,long revision,List<String> actions) throws IOException {
        return commit(script,revision,actions,null);
    }

    private static boolean inboxAcked(SQLiteDatabase db,String script,String source) {
        try(Cursor c=db.rawQuery("SELECT 1 FROM inbox_acks WHERE script=? AND source=?",
                new String[]{script,source})) {return c.moveToFirst();}
    }

    synchronized boolean inboxAcked(String script,String source) {
        return inboxAcked(getReadableDatabase(),script,source);
    }
    synchronized void forgetInboxAck(String script,String source) {
        getWritableDatabase().delete("inbox_acks","script=? AND source=?",new String[]{script,source});
    }
    synchronized void purgeOldInboxAcks(String session) {
        if(file.exists())getWritableDatabase().delete("inbox_acks","substr(source,1,?)<>?",
                new String[]{Integer.toString(session.length()+1),session+":"});
    }

    /** The receipt is written in the same SQL transaction as the decision.
     * A duplicate must never apply state or emit an IRC effect twice. */
    synchronized boolean commit(String script,long revision,List<String> actions,String source) throws IOException {
        Projection p=pending.remove(script);
        if(p==null||p.snapshot.version!=revision)throw new IOException("Stale AutoMod storage revision");
        if(actions==null||actions.size()%3!=0||actions.size()>LuaDiagnosticService.MAX_ACTIONS*3)
            throw new IOException("Invalid AutoMod storage transaction");
        try {
            SQLiteDatabase db=migrated(script);
            db.beginTransaction();
            try {
                if(source!=null&&(source.isEmpty()||inboxAcked(db,script,source)))
                    throw new IOException("AutoMod event already committed or invalid receipt");
                Map<String,String> values=settings(db,script);
                boolean changed=false;
                LuaAutoModSamples.Row completedSample=null;
                Map<String,String> watchState=p.watch==null?null:p.watch.values();
                boolean watchChanged=false, statRecorded=false,watchDone=false,infractionRecorded=false;
                LuaAutoModWatch.Ref watchUpdate=null;
                for(int i=0;i<actions.size();i+=3) {
                    String op=actions.get(i),key=actions.get(i+1),value=actions.get(i+2);
                    if(!"store".equals(op)&&!"erase".equals(op))continue;
                    if(!LuaScriptStorage.validKey(key))throw new IOException("Invalid AutoMod storage key");
                    if("store".equals(op)&&!LuaScriptStorage.validValue(value))throw new IOException("Invalid AutoMod storage value");
                    if("erase".equals(op)&&!"1".equals(value))throw new IOException("Invalid AutoMod erase value");
                    if(LuaAutoModConfig.reserved(key)) {
                        if(p.node>0)throw new IOException("AutoMod preferences cannot change during a moderation decision");
                        LuaAutoModConfig.apply(new LuaAutoModConfigStorage(db,script),p.server,op,key,value);
                        changed=true;
                    } else if(LuaAutoModConfig.legacy(key)) {
                        throw new IOException("Obsolete AutoMod configuration protocol; update script");
                    } else if(LuaAutoModStats.reserved(key)) {
                        if(!"store".equals(op)||!LuaAutoModStats.RECORD.equals(key)||p.watch==null||
                                p.node<=0||statRecorded)
                            throw new IOException("Invalid AutoMod statistic action");
                        LuaAutoModStatsStorage.record(db,script,p.server,p.watch.channel,p.at,LuaAutoModStats.category(value));
                        statRecorded=true;changed=true;
                    } else if(LuaAutoModWatch.protocol(key)) {
                        if(!"store".equals(op)||!LuaAutoModWatch.DONE.equals(key)||p.watch==null||
                                p.watch.selection==null||watchDone||p.node<=0)
                            throw new IOException("Invalid watchdog completion");
                        watchUpdate=p.watch.selection.update(value);watchDone=true;
                    } else if(LuaAutoModWatch.key(key)) {
                        if(watchState==null||p.node<=0||!LuaAutoModWatch.META.equals(key))
                            throw new IOException("Unverified or obsolete watchdog write");
                        if("store".equals(op))watchState.put(key,value);
                        else watchState.remove(key);
                        watchChanged=true;
                    } else if(LuaAutoModSamples.reserved(key)) {
                        if(!"store".equals(op)||!LuaAutoModSamples.DONE.equals(key)||p.sample==null||completedSample!=null)
                            throw new IOException("Invalid AutoMod sample action");
                        completedSample=p.sample.record(value);
                    } else if(RECORD_INFRACTION.equals(key)) {
                        if(!"store".equals(op)||p.node<=0||!p.nodes.contains(p.node)||infractionRecorded||
                                !value.matches("[1-5]"))
                            throw new IOException("Invalid scoped infraction write");
                        int level=Integer.parseInt(value);
                        writeRow(db,script,new Row(p.server,p.instance,p.node,level,p.at,p.epoch));
                        infractionRecorded=true;changed=true;
                    } else if(INFRACTION.equals(key)||shardKey(key)||obsolete(key)) {
                        throw new IOException("Read-only or obsolete AutoMod infraction protocol");
                    } else {
                        if(LuaAutoModStats.legacyKey(key))statsMigrated.remove(script);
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
                if(p.watch!=null&&p.watch.selection!=null&&!watchDone)
                    throw new IOException("Missing watchdog completion");
                if(watchChanged||watchUpdate!=null) {
                    writeWatchdog(db,script,p,watchState,watchUpdate);
                    changed=true;
                }
                if(p.sample!=null) {
                    if(completedSample==null)throw new IOException("Missing AutoMod sample completion");
                    if(completedSample.useful()) {
                        writeSample(db,script,p,completedSample);changed=true;
                    }
                }
                if(source!=null)db.execSQL("INSERT INTO inbox_acks(script,source) VALUES(?,?)",
                        new Object[]{script,source});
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

    synchronized void exportConfig(String script,java.io.OutputStream out) throws IOException {
        LuaAutoModConfigStorage.write(migrated(script),script,out);
    }

    synchronized void restoreConfig(String script,java.io.InputStream in) throws IOException {
        SQLiteDatabase db=migrated(script);
        db.beginTransaction();
        try {
            for(String table:LuaAutoModConfigStorage.TABLES)
                db.delete(table,"script=?",new String[]{script});
            LuaAutoModConfigStorage.read(db,script,in);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    synchronized void exportStats(String script,java.io.OutputStream out) throws IOException {
        LuaAutoModStatsStorage.write(migrated(script),script,out);
    }

    synchronized void restoreStats(String script,java.io.InputStream in) throws IOException {
        SQLiteDatabase db=migrated(script);
        db.beginTransaction();
        try {
            LuaAutoModStatsStorage.read(db,script,in);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    synchronized void remove(String script) {
        pending.remove(script);
        statsMigrated.remove(script);
        if(!file.exists())return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            for(String table:new String[]{"watchdogs","sample_owners","infractions","settings","migrated"})
                db.delete(table,"script=?",new String[]{script});
            for(String table:LuaAutoModConfigStorage.TABLES)
                db.delete(table,"script=?",new String[]{script});
            for(String table:LuaAutoModStatsStorage.TABLES)
                db.delete(table,"script=?",new String[]{script});
            db.delete("inbox_acks","script=?",new String[]{script});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    synchronized void clearAll() {
        pending.clear();
        statsMigrated.clear();
        lastStatsPrune=0;
        if(!file.exists())return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            for(String table:new String[]{"watchdogs","sample_owners","infractions","settings","migrated"})db.delete(table,null,null);
            for(String table:LuaAutoModConfigStorage.TABLES)db.delete(table,null,null);
            for(String table:LuaAutoModStatsStorage.TABLES)db.delete(table,null,null);
            db.delete("inbox_acks",null,null);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
}
