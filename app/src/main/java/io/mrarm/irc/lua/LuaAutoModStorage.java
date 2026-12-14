package io.mrarm.irc.lua;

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

/**
 * Shared Lua durable state, isolated by installed script UUID. AutoMod infraction rows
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
    private final Map<String,LuaScriptStorage.Snapshot> generic = new HashMap<>();
    private long lastStatsPrune;
    // Only completed migrations in this open database instance. The durable
    // SQL marker is authoritative again after close/remove/restore.
    private final java.util.Set<String> stateMigrated=new java.util.HashSet<>();
    private SQLiteDatabase migrationDatabase;

    @Override public synchronized void close() {
        pending.clear();generic.clear();stateMigrated.clear();
        migrationDatabase=null;lastStatsPrune=0;
        super.close();
    }

    LuaAutoModStorage(Context context, File directory, LuaScriptStorage legacy) {
        super(context, new File(directory,"automod.sqlite").getAbsolutePath(), null, 10);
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
        LuaAutoModStatsStorage.create(db);
        createInboxReceipt(db);
        LuaAutoModConfigStorage.create(db);
    }

    private static void createInboxReceipt(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inbox_acks(script TEXT PRIMARY KEY,source TEXT NOT NULL) WITHOUT ROWID");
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

    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion<1||oldVersion>=newVersion||newVersion>10)
            throw new IllegalStateException("Unsupported AutoMod database schema");
        if(oldVersion<2&&newVersion>=2)createSamples(db);
        if(oldVersion<4&&newVersion>=4)LuaAutoModStatsStorage.create(db);
        if(oldVersion<7&&newVersion>=7) {
            LuaAutoModConfigStorage.create(db);
            try {LuaAutoModConfigStorage.migrateAll(db);}
            catch(IOException failure){throw new IllegalStateException("Cannot migrate AutoMod preferences",failure);}
        }
        if(oldVersion<8) {
            // Retired A/B1 state is not B2/C evidence or infraction history.
            db.execSQL("DROP TABLE IF EXISTS watch_refs");
            db.execSQL("DROP TABLE IF EXISTS watchdogs");
            db.delete("settings","k LIKE 'v4.watch.%'",null);
            try {LuaAutoModConfigStorage.normalizeAll(db);}
            catch(IOException failure){throw new IllegalStateException("Cannot normalize AutoMod preferences",failure);}
        }
        // An APK upgrade starts a new host session. Its predecessor's inbox
        // is abandoned, not replayed; durable moderation state is unchanged.
        if(oldVersion<9) {
            db.execSQL("DROP TABLE IF EXISTS inbox_acks");
            createInboxReceipt(db);
        }
        // The helper wraps the entire upgrade in a transaction.
        if(oldVersion<10) LuaAutoModStatsStorage.migrateAll(db);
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
        final String channel;
        Projection(LuaScriptStorage.Snapshot snapshot,String server,String instance,long node,long at,long epoch,
                   List<Long> nodes,LuaAutoModSamples.Summary sample,String channel) {
            this.snapshot=snapshot;this.server=server;this.instance=instance;this.node=node;
            this.at=at;this.epoch=epoch;this.nodes=nodes;this.sample=sample;this.channel=channel;
        }
    }

    private static void writeRow(SQLiteDatabase db,String script,Row row) {
        db.execSQL("INSERT OR REPLACE INTO infractions(script,server,instance,node,level,at,epoch) VALUES(?,?,?,?,?,?,?)",
                new Object[]{script,row.server,row.instance,row.node,row.level,row.at,row.epoch});
    }

    private static void writeSetting(SQLiteDatabase db,String script,String key,String value) {
        db.execSQL("INSERT OR REPLACE INTO settings(script,k,v) VALUES(?,?,?)",
                new Object[]{script,key,value});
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
        return migrated(script,true);
    }

    private SQLiteDatabase migrated(String script,boolean autoMod) throws IOException {
        if(!LuaScriptStorage.validId(script))throw new IOException("Invalid AutoMod script");
        SQLiteDatabase db=getWritableDatabase();
        if(migrationDatabase!=db) {
            stateMigrated.clear();generic.clear();migrationDatabase=db;
        }
        if(!stateMigrated.contains(script)) {
            boolean ready;
            try(Cursor c=db.rawQuery("SELECT 1 FROM migrated WHERE script=?",new String[]{script})) {
                ready=c.moveToFirst();
            }
            if(!ready) {
                Map<String,String> previous=legacy.read(script);
                installValues(db,script,previous,autoMod,false);
            }
            // If cleanup fails, retry on the next access. Do not query or stat
            // the old file again after confirmed cleanup in this instance.
            if(legacy.deleteIfPresent(script))stateMigrated.add(script);
        }
        return db;
    }


    /** Import an old local file or portable backup, within the caller's transaction. */
    private static void importValues(SQLiteDatabase db,String script,Map<String,String> previous,
                                     boolean autoMod) throws IOException {
        for(Map.Entry<String,String> e:previous.entrySet()) {
            if(!autoMod)writeSetting(db,script,e.getKey(),e.getValue());
            else if(shardKey(e.getKey())) {
                for(String line:e.getValue().split("\n")) {
                    Row row=Row.parse(line);
                    if(row==null)continue;
                    if(!row.shard().equals(e.getKey()))throw new IOException("Invalid infraction shard");
                    writeRow(db,script,row);
                }
            } else if(LuaAutoModStats.legacyKey(e.getKey())) {
                LuaAutoModStatsStorage.importShard(db,script,e.getKey(),e.getValue());
            } else if(!obsolete(e.getKey())&&!LuaAutoModSamples.reserved(e.getKey())&&!e.getKey().startsWith("v4.watch.")&&!LuaAutoModStats.reserved(e.getKey())&&
                    !INFRACTION.equals(e.getKey())&&!RECORD_INFRACTION.equals(e.getKey())&&
                    !LuaAutoModConfig.reserved(e.getKey())&&!LuaAutoModConfig.legacy(e.getKey()))
                writeSetting(db,script,e.getKey(),e.getValue());
        }
        if(autoMod)LuaAutoModConfig.migrate(new LuaAutoModConfigStorage(db,script),
                previous.get("v4.cfg"),previous.get("v4.allow"));
    }

    private static boolean writeDelta(SQLiteDatabase db,String script,Map<String,String> before,
                                      Map<String,String> after) {
        if(before.equals(after))return false;
        for(String key:before.keySet())
            if(!after.containsKey(key))db.delete("settings","script=? AND k=?",new String[]{script,key});
        for(Map.Entry<String,String> entry:after.entrySet())
            if(!entry.getValue().equals(before.get(entry.getKey())))
                writeSetting(db,script,entry.getKey(),entry.getValue());
        return true;
    }

    /** Ordinary scripts retain their unchanged revision and never rewrite a whole file. */
    synchronized LuaScriptStorage.Snapshot snapshot(String script) throws IOException {
        try {
            SQLiteDatabase db=migrated(script,false);
            LuaScriptStorage.Snapshot state=generic.get(script);
            if(state==null) {
                Map<String,String> values=settings(db,script);
                LuaScriptStorage.checkTotal(values);
                state=legacy.newSnapshot(values);
                generic.put(script,state);
            }
            return state;
        }catch(RuntimeException failure){throw new IOException("Cannot read Lua storage",failure);}
    }

    synchronized LuaScriptStorage.Snapshot applyBatch(String script,long revision,List<String> actions)
            throws IOException {
        LuaScriptStorage.Snapshot state=snapshot(script);
        if(state.version!=revision)throw new IOException("Stale Lua storage revision");
        validateActions(actions);
        Map<String,String> before=state.copyValues(),after=LuaStorageQuota.apply(before,actions);
        if(before.equals(after))return state;
        try {
            SQLiteDatabase db=migrated(script,false);
            db.beginTransaction();
            try {
                writeDelta(db,script,before,after);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            LuaScriptStorage.Snapshot committed=legacy.newSnapshot(after);
            generic.put(script,committed);
            return committed;
        }catch(RuntimeException failure){
            generic.remove(script);
            throw new IOException("Cannot commit Lua storage",failure);
        }
    }

    private static void validateActions(List<String> actions) throws IOException {
        if(actions==null||actions.size()%3!=0||actions.size()>LuaDiagnosticService.MAX_ACTIONS*3)
            throw new IOException("Invalid Lua storage transaction");
    }

    /** Only staging (or an explicit storage restore) replaces the portable state. */
    synchronized void restorePortable(String script,Map<String,String> values,boolean autoMod) throws IOException {
        if(!LuaScriptStorage.validId(script))throw new IOException("Invalid Lua script");
        LuaScriptStorage.checkTotal(values);
        pending.remove(script);generic.remove(script);stateMigrated.remove(script);
        installValues(getWritableDatabase(),script,values,autoMod,true);
        if(legacy.deleteIfPresent(script))stateMigrated.add(script);
    }

    private static void installValues(SQLiteDatabase db,String script,Map<String,String> values,
                                      boolean autoMod,boolean replace) throws IOException {
        db.beginTransaction();
        try {
            if(replace)deleteState(db,"script=?",new String[]{script});
            importValues(db,script,values,autoMod);
            db.execSQL("INSERT INTO migrated(script) VALUES(?)",new Object[]{script});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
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
        try(Cursor c=nodeQuery(db,"SELECT node,level,at FROM infractions WHERE script=? AND server=? AND instance=? AND epoch=? AND at>? AND at<=? AND node IN ",
                " ORDER BY level DESC,at DESC,node ASC LIMIT 1",script,server,instance,epoch,at-TTL,at,nodes)) {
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
            LuaAutoModConfigStorage preferences=new LuaAutoModConfigStorage(db,script);
            long currentEpoch=(command==null||command.trim().isEmpty()
                    ?preferences.projectEvent(values,server,channel,account)
                    :LuaAutoModConfig.project(preferences,values,server,channel,account,command)),node=0;
            String instance="";
            List<Long> nodes=new ArrayList<>();
            String scope=LuaAutoModStats.scope(channel)?channel.toLowerCase(Locale.ROOT):null;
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
                    Row strongest=best(db,script,server,instance,nodes,at,currentEpoch);
                    values.put(INFRACTION,strongest==null?"0,0":strongest.projection());
                }
            }
            LuaScriptStorage.checkTotal(values);
            LuaScriptStorage.Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,server,instance,node,at,currentEpoch,nodes,null,scope));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot read AutoMod database",failure);}
    }

    /** First callback classifies the message; stream its verified component's
     * historical rows and send only fixed-size sufficient statistics back. */
    synchronized LuaScriptStorage.Snapshot prepareSamples(String script,long revision,String channel,
                                                            String description) throws IOException {
        Projection p=pending.get(script);
        if(p==null||p.snapshot.version!=revision||p.sample!=null||
                p.node<=0||
                !p.nodes.contains(p.node)||p.channel==null||channel==null||!p.channel.equals(channel.toLowerCase(Locale.ROOT)))
            throw new IOException("Stale or unverified AutoMod sample request");
        try {
            SQLiteDatabase db=migrated(script);
            LuaAutoModSamples.Description d=LuaAutoModSamples.Description.parse(description,p.at);
            LuaAutoModSamples.Summary summary=new LuaAutoModSamples.Summary(d,p.at,p.channel);
            List<String> batch=new ArrayList<>(250);
            for(Long node:p.nodes) {
                batch.add(Long.toString(node));
                if(batch.size()==250) {
                    readSamples(db,script,p,batch,summary);batch.clear();
                }
            }
            if(!batch.isEmpty())readSamples(db,script,p,batch,summary);
            Map<String,String> values=p.snapshot.copyValues();
            values.put(LuaAutoModSamples.RESULT,summary.finish());
            LuaScriptStorage.checkTotal(values);
            LuaScriptStorage.Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,p.server,p.instance,p.node,p.at,p.epoch,
                    p.nodes,summary,p.channel));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot prepare AutoMod samples",failure);}
    }

    private static Cursor nodeQuery(SQLiteDatabase db,String sql,String suffix,String script,String server,
                                    String instance,long epoch,long from,long to,List<String> nodes) {
        List<String> args=new ArrayList<>(6+nodes.size());
        java.util.Collections.addAll(args,script,server,instance,Long.toString(epoch),Long.toString(from),Long.toString(to));
        args.addAll(nodes);
        return db.rawQuery(sql+"("+String.join(",",java.util.Collections.nCopies(nodes.size(),"?"))+")"+suffix,
                args.toArray(new String[0]));
    }

    private static void readSamples(SQLiteDatabase db,String script,Projection p,
                                    List<String> nodes,LuaAutoModSamples.Summary summary) {
        try(Cursor c=nodeQuery(db,"SELECT s.at,s.channel,s.slow,s.exact_hash,s.ad_hash,s.flags,s.family,s.form,s.c_talk,s.b_report,s.c_report "
                +"FROM sample_owners o JOIN samples s ON s.owner=o.id WHERE o.script=? AND o.server=? AND o.instance=? AND o.epoch=? AND s.at>=? AND s.at<=? AND o.node IN ",
                "",script,p.server,p.instance,p.epoch,p.at-LuaAutoModSamples.TTL,p.at,nodes)) {
            while(c.moveToNext())summary.accept(new LuaAutoModSamples.Row(c.getLong(0),c.getString(1),
                    c.getInt(2)!=0,c.getLong(3),c.getLong(4),c.getInt(5),c.getInt(6),c.getInt(7),
                    c.getInt(8)!=0,c.getInt(9)!=0,c.getInt(10)!=0));
        }
    }

    private static void writeSample(SQLiteDatabase db,String script,Projection p,LuaAutoModSamples.Row row) {
        if(!row.useful())return;
        db.execSQL("INSERT OR IGNORE INTO sample_owners(script,server,instance,node,epoch) VALUES(?,?,?,?,?)",
                new Object[]{script,p.server,p.instance,p.node,p.epoch});
        // The scalar subquery must resolve an owner: the NOT NULL foreign key
        // rejects a missing owner, rolling back the enclosing event transaction.
        db.execSQL("INSERT INTO samples(owner,at,channel,slow,exact_hash,ad_hash,flags,family,form,c_talk,b_report,c_report)"
                +" VALUES((SELECT id FROM sample_owners WHERE script=? AND server=? AND instance=? AND node=? AND epoch=?),?,?,?,?,?,?,?,?,?,?,?)",
                new Object[]{script,p.server,p.instance,p.node,p.epoch,row.at,row.channel,row.slow?1:0,
                        row.exact,row.ad,row.flags,row.family,row.form,row.cTalk?1:0,row.bReport?1:0,row.cReport?1:0});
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

    /** One exact receipt per script, atomically replaced with its decision.
     * The serial dispatcher removes this row before starting the next one.
     * A sandbox restart replays from the oldest surviving row. */
    synchronized boolean commit(String script,long revision,List<String> actions,String source) throws IOException {
        Projection p=pending.remove(script);
        if(p==null||p.snapshot.version!=revision)throw new IOException("Stale AutoMod storage revision");
        validateActions(actions);
        try {
            SQLiteDatabase db=migrated(script);
            db.beginTransaction();
            try {
                if(source!=null&&(source.isEmpty()||inboxAcked(db,script,source)))
                    throw new IOException("AutoMod event already committed or invalid receipt");
                // Sample/infraction/statistic actions cannot touch generic
                // settings. Read them only for an actual generic mutation.
                LuaStorageQuota.Editor editor=null;
                Map<String,String> before=null;
                boolean changed=false;
                LuaAutoModSamples.Row completedSample=null;
                boolean statRecorded=false,infractionRecorded=false;
                for(int i=0;i<actions.size();i+=3) {
                    String op=actions.get(i),key=actions.get(i+1),value=actions.get(i+2);
                    if(!"store".equals(op)&&!"erase".equals(op))continue;
                    int size=LuaStorageQuota.mutationBytes(op,key,value);
                    if(LuaAutoModConfig.reserved(key)) {
                        if(p.node>0)throw new IOException("AutoMod preferences cannot change during a moderation decision");
                        LuaAutoModConfig.apply(new LuaAutoModConfigStorage(db,script),p.server,op,key,value);
                        changed=true;
                    } else if(LuaAutoModConfig.legacy(key)) {
                        throw new IOException("Obsolete AutoMod configuration protocol; update script");
                    } else if(LuaAutoModStats.legacyKey(key)) {
                        throw new IOException("Retired AutoMod statistics protocol; update script");
                    } else if(LuaAutoModStats.reserved(key)) {
                        if(!"store".equals(op)||!LuaAutoModStats.RECORD.equals(key)||p.channel==null||
                                p.node<=0||!p.nodes.contains(p.node)||statRecorded)
                            throw new IOException("Invalid AutoMod statistic action");
                        LuaAutoModStatsStorage.record(db,script,p.server,p.channel,p.at,LuaAutoModStats.category(value));
                        statRecorded=true;changed=true;
                    } else if(key.startsWith("v4.watch.")) {
                        throw new IOException("Retired AutoMod watchdog protocol; update script");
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
                        if(editor==null) {
                            before=settings(db,script);
                            editor=new LuaStorageQuota.Editor(before);
                        }
                        editor.change(key,value,size);
                    }
                }
                if(editor!=null)changed|=writeDelta(db,script,before,editor.values);
                if(p.sample!=null) {
                    if(completedSample==null)throw new IOException("Missing AutoMod sample completion");
                    if(completedSample.useful()) {
                        writeSample(db,script,p,completedSample);changed=true;
                    }
                }
                if(source!=null)db.execSQL("INSERT OR REPLACE INTO inbox_acks(script,source) VALUES(?,?)",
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
        pending.remove(script);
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
        pending.remove(script);
        SQLiteDatabase db=migrated(script);
        db.beginTransaction();
        try {
            LuaAutoModStatsStorage.read(db,script,in);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    synchronized void remove(String script) {
        pending.remove(script);generic.remove(script);
        stateMigrated.remove(script);
        if(!file.exists())return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            deleteState(db,"script=?",new String[]{script});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    private static void deleteState(SQLiteDatabase db,String where,String[] args) {
        for(String table:new String[]{"sample_owners","infractions","settings","migrated","inbox_acks"})
            db.delete(table,where,args);
        for(String table:LuaAutoModConfigStorage.TABLES)db.delete(table,where,args);
        for(String table:LuaAutoModStatsStorage.TABLES)db.delete(table,where,args);
    }

    synchronized void clearAll() {
        pending.clear();generic.clear();
        stateMigrated.clear();
        lastStatsPrune=0;
        if(!file.exists())return;
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            deleteState(db,null,null);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
}
