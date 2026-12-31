package io.mrarm.irc.lua;
import io.mrarm.irc.lua.LuaAutoModSamples.Summary;
import io.mrarm.irc.lua.LuaScriptStorage.Snapshot;
import java.io.OutputStream;
import java.io.InputStream;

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
import java.util.Set;
import java.util.HashSet;

/** UUID-scoped durable Lua state. SQLite retains infractions; Lua receives the
 * strongest level/time. Verified sender, scope and epoch bind atomic writes. */
final class LuaAutoModStorage extends SQLiteOpenHelper {
    private long bufferedCount,flushedCount,flushTransactions,immediateTransactions;
    synchronized long[] performanceCounters() {return new long[]{bufferedCount,flushedCount,
            flushTransactions,immediateTransactions};}
    private static final long TTL = 86400L;
    static final String INFRACTION="v4.infraction", RECORD_INFRACTION="v4.infraction.record";
    private final File file;
    private final Context context;
    private final LuaScriptStorage legacy;
    private final Map<String, Projection> pending = new HashMap<>();
    private final Map<String,Snapshot> baseStates = new HashMap<>();
    /** Samples from completed, non-sanctioning decisions, visible before their disk flush. */
    private final List<BufferedSample> bufferedSamples = new ArrayList<>();
    private final Map<String,Set<String>> bufferedReceipts = new HashMap<>();
    // Only receipts whose inbox rows have already been deleted may be retired.
    private final Map<String,Set<String>> retiredReceipts = new HashMap<>();
    private boolean bufferedCommitUncertain;
    private static final int BUFFERED_SAMPLE_LIMIT=2048;
    private static final class BufferedSample {
        final String script;
        final Projection projection;
        final LuaAutoModSamples.Row row;
        BufferedSample(String script,Projection projection,LuaAutoModSamples.Row row) {
            this.script=script;
            this.projection=new Projection(null,projection.server,projection.instance,projection.node,
                    projection.at,projection.epoch,java.util.Collections.emptyList(),null,projection.channel);
            this.row=row;
        }
    }
    private long lastStatsPrune;
    // Bounded cache of exact identity components. SQLite remains authoritative.
    private final java.util.LinkedHashMap<String,SampleCache> sampleCache =
            new java.util.LinkedHashMap<>(32,0.75f,true);
    private static final int SAMPLE_CACHE_ENTRIES=32, SAMPLE_CACHE_ROWS=4096;
    private static final class SampleCache {
        final String script,server,instance;
        final long epoch,from;
        final List<Long> nodes;
        final List<LuaAutoModSamples.Row> rows;
        final LuaAutoModSamples.Incremental incremental=new LuaAutoModSamples.Incremental();
        SampleCache(String script,Projection p,List<LuaAutoModSamples.Row> rows) {
            this.script=script;server=p.server;instance=p.instance;epoch=p.epoch;
            from=p.at-LuaAutoModSamples.TTL;nodes=new ArrayList<>(p.nodes);this.rows=rows;
        }
    }
    private static String sampleKey(String script,Projection p) {
        return script+"|"+p.server+"|"+p.instance+"|"+p.epoch+"|"+p.nodes;
    }
    private void updateSampleCaches(String script,Projection p,LuaAutoModSamples.Row row) {
        if(row==null||!row.useful())return;
        java.util.Iterator<SampleCache> it=sampleCache.values().iterator();
        while(it.hasNext()) {
            SampleCache c=it.next();
            if(c.script.equals(script)&&c.server.equals(p.server)&&c.instance.equals(p.instance)
                    &&c.epoch==p.epoch&&c.nodes.contains(p.node)) {
                if(c.rows.size()>=SAMPLE_CACHE_ROWS)it.remove();
                else c.rows.add(row);
            }
        }
    }
    // Memoized migrations; SQL is authoritative after close/remove/restore.
    private final java.util.Set<String> stateMigrated=new java.util.HashSet<>();
    private SQLiteDatabase migrationDatabase;

    @Override public synchronized void close() {
        try { flushBufferedSamples(); }
        catch(IOException failure) { android.util.Log.e("TIARCA-Lua","Cannot flush AutoMod samples on close",failure); }
        pending.clear();baseStates.clear();stateMigrated.clear();sampleCache.clear();
        migrationDatabase=null;lastStatsPrune=0;
        super.close();
    }

    LuaAutoModStorage(Context context, File directory, LuaScriptStorage legacy) {
        super(context, new File(directory,"automod.sqlite").getAbsolutePath(), null, 13);
        this.file = new File(directory,"automod.sqlite");
        this.context = context.getApplicationContext();
        this.legacy = legacy;
    }

    /** Idle maintenance; never create an unused database. */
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
        createRepetitionHistory(db);
        LuaAutoModStatsStorage.create(db);
        createInboxReceipt(db);
        LuaAutoModConfigStorage.create(db);
    }

    private static void createInboxReceipt(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inbox_acks(script TEXT NOT NULL,source TEXT NOT NULL,PRIMARY KEY(script,source)) WITHOUT ROWID");
    }

    private static void createSamples(SQLiteDatabase db) {
        // Store UUIDs and node/epoch once per sample owner.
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

    /** Aggregate repetition groups and conversational credit share the sample owner scope. */
    private static void createRepetitionHistory(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE repetition_groups(id INTEGER PRIMARY KEY,owner INTEGER NOT NULL REFERENCES sample_owners(id) ON DELETE CASCADE,"
                +"representative BLOB NOT NULL,at INTEGER NOT NULL,occurrences INTEGER NOT NULL CHECK(occurrences>0),"
                +"initial_credit INTEGER NOT NULL CHECK(initial_credit IN (0,1)))");
        db.execSQL("CREATE INDEX repetition_groups_scope ON repetition_groups(owner,at)");
        db.execSQL("CREATE INDEX repetition_groups_expiry ON repetition_groups(at)");
        db.execSQL("CREATE TABLE conversation_credit(owner INTEGER PRIMARY KEY REFERENCES sample_owners(id) ON DELETE CASCADE,"
                +"score INTEGER NOT NULL,at INTEGER NOT NULL,last_normal INTEGER NOT NULL,"
                +"extra INTEGER NOT NULL CHECK(extra IN (0,1)))");
        db.execSQL("CREATE INDEX conversation_credit_expiry ON conversation_credit(at)");
    }

    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion<1||oldVersion>=newVersion||newVersion>13)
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
        // APK upgrade abandons the previous session's inbox, not durable state.
        if(oldVersion<9) {
            db.execSQL("DROP TABLE IF EXISTS inbox_acks");
            createInboxReceipt(db);
        }
        if(oldVersion<10) LuaAutoModStatsStorage.migrateAll(db);
        if(oldVersion<11) LuaAutoModConfigStorage.seedLegacy(db,null);
        if(oldVersion<13&&newVersion>=13)createRepetitionHistory(db);
        if(oldVersion>=9 && oldVersion<12) {
            db.execSQL("ALTER TABLE inbox_acks RENAME TO inbox_acks_old");
            createInboxReceipt(db);
            db.execSQL("INSERT INTO inbox_acks(script,source) SELECT script,source FROM inbox_acks_old");
            db.execSQL("DROP TABLE inbox_acks_old");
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
        final Snapshot snapshot;
        final String server,instance;
        final long node,at,epoch;
        final List<Long> nodes;
        final Summary sample;
        final String channel;
        Projection(Snapshot snapshot,String server,String instance,long node,long at,long epoch,
                   List<Long> nodes,Summary sample,String channel) {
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
    private SQLiteDatabase migrated(String script,boolean autoMod) throws IOException {
        if(!LuaScriptStorage.validId(script))throw new IOException("Invalid AutoMod script");
        SQLiteDatabase db=getWritableDatabase();
        if(migrationDatabase!=db) {
            stateMigrated.clear();baseStates.clear();sampleCache.clear();migrationDatabase=db;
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
            // Retry failed cleanup; memoize only after the old file is gone.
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
        if(autoMod) {
            LuaAutoModConfig.migrate(new LuaAutoModConfigStorage(db,script),
                    previous.get("v4.cfg"),previous.get("v4.allow"));
            if(previous.containsKey("v4.cfg")||previous.containsKey("v4.allow"))
                LuaAutoModConfigStorage.seedLegacy(db,script);
        }
    }

    private boolean writeDelta(SQLiteDatabase db,String script,Map<String,String> before,
                                      Map<String,String> after) {
        if(before.equals(after))return false;
        baseStates.remove(script);
        for(String key:before.keySet())
            if(!after.containsKey(key))db.delete("settings","script=? AND k=?",new String[]{script,key});
        for(Map.Entry<String,String> entry:after.entrySet())
            if(!entry.getValue().equals(before.get(entry.getKey())))
                writeSetting(db,script,entry.getKey(),entry.getValue());
        return true;
    }

    /** Ordinary scripts retain unchanged revisions. */
    synchronized Snapshot snapshot(String script) throws IOException {
        try {
            SQLiteDatabase db=migrated(script,false);
            return baseState(db,script);
        }catch(RuntimeException failure){throw new IOException("Cannot read Lua storage",failure);}
    }

    private Snapshot baseState(SQLiteDatabase db,String script) throws IOException {
        Snapshot state=baseStates.get(script);
        if(state==null){
            Map<String,String> values=settings(db,script);
            LuaScriptStorage.checkTotal(values);
            baseStates.put(script,state=legacy.newSnapshot(values));
        }
        return state;
    }

    synchronized Snapshot applyBatch(String script,long revision,List<String> actions,String source)
            throws IOException {
        Snapshot state=snapshot(script);
        if(state.version!=revision)throw new IOException("Stale Lua storage revision");
        validateActions(actions);
        Map<String,String> before=null,after=null;
        for(int i=0;i<actions.size();i+=3)
            if("store".equals(actions.get(i))||"erase".equals(actions.get(i))){
                before=state.copyValues();after=LuaStorageQuota.apply(before,actions);break;
            }
        boolean changed=before!=null&&!before.equals(after);
        if(source==null&&!changed)return state;
        try {
            SQLiteDatabase db=migrated(script,false);
            db.beginTransaction();
            try {
                claimReceipt(db,script,source);
                if(changed)writeDelta(db,script,before,after);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            if(!changed)return state;
            Snapshot committed=legacy.newSnapshot(after);
            baseStates.put(script,committed);
            return committed;
        }catch(RuntimeException failure){
            baseStates.remove(script);
            throw new IOException("Cannot commit Lua storage",failure);
        }
    }

    private static void validateActions(List<String> actions) throws IOException {
        if(actions==null||actions.size()%3!=0||actions.size()>LuaDiagnosticService.MAX_ACTIONS*3)
            throw new IOException("Invalid Lua storage transaction");
    }

    /** Only staging (or an explicit storage restore) replaces the portable state. */
    synchronized void restorePortable(String script,Map<String,String> values,boolean autoMod) throws IOException {
        flushBufferedSamples();
        if(!LuaScriptStorage.validId(script))throw new IOException("Invalid Lua script");
        // h.epoch is a destination-local monotonic generation for journal IDs.
        // Keep the installed high-water mark while applying portable h.cfg.*
        // and script settings, and never import a source device's epoch.
        Map<String,String> safeValues=new HashMap<>(values);
        String localEpoch;
        try { localEpoch=baseState(migrated(script,true),script).value("h.epoch"); }
        catch(RuntimeException failure) { throw new IOException("Cannot preserve local Harvester epoch",failure); }
        if(localEpoch!=null)safeValues.put("h.epoch",localEpoch);
        LuaScriptStorage.checkTotal(safeValues);
        pending.remove(script);baseStates.remove(script);stateMigrated.remove(script);sampleCache.clear();
        installValues(getWritableDatabase(),script,safeValues,autoMod,true);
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

    /** Batch size bounds SQL arguments, not the related identity component. */
    private static final int NODE_BATCH=250;

    private static Row best(SQLiteDatabase db,String script,String server,String instance,
                            List<Long> nodes,long at,long epoch) throws IOException {
        Row best=null;
        for(int offset=0;offset<nodes.size();offset+=NODE_BATCH)
            try(Cursor c=nodeQuery(db,"SELECT node,level,at FROM infractions WHERE script=? AND server=? AND instance=? AND epoch=? AND at>? AND at<=? AND node IN ",
                    " ORDER BY level DESC,at DESC,node ASC LIMIT 1",script,server,instance,epoch,at-TTL,at,nodes,offset)){
                if(c.moveToFirst()){
                    int level=c.getInt(1);
                    long date=c.getLong(2);
                    if(best==null||level>best.level||(level==best.level&&date>best.at))
                        best=new Row(server,instance,c.getLong(0),level,date,epoch);
                }
            }
        return best;
    }

    synchronized boolean observationAllowed(String script,String server,String channel) throws IOException {
        if(!LuaAutoModConfig.channel(channel))return false;
        LuaAutoModConfigStorage rows=new LuaAutoModConfigStorage(migrated(script,true),script);
        return rows.observationAllowed(server,channel);
    }

    synchronized Snapshot snapshot(String script,String server,String wire,long at,boolean timer,
                                                    String channel,String command,String account) throws IOException {
        try {
            SQLiteDatabase db=migrated(script,true);
            if(timer) {
                sampleCache.clear();
                // Timer prunes only its own inbox-ordered script history.
                db.beginTransaction();
                try {
                    db.delete("infractions","script=? AND at<=?",new String[]{script,Long.toString(at-TTL)});
                    db.delete("samples","at<? AND owner IN (SELECT id FROM sample_owners WHERE script=?)",
                            new String[]{Long.toString(at-LuaAutoModSamples.TTL),script});
                    db.delete("repetition_groups","at<? AND owner IN (SELECT id FROM sample_owners WHERE script=?)",new String[]{Long.toString(at-TTL),script});
                    db.delete("conversation_credit","at<? AND owner IN (SELECT id FROM sample_owners WHERE script=?)",new String[]{Long.toString(at-TTL),script});
                    db.execSQL("DELETE FROM sample_owners WHERE script=? AND NOT EXISTS (SELECT 1 FROM samples WHERE samples.owner=sample_owners.id)"
                            +" AND NOT EXISTS (SELECT 1 FROM repetition_groups WHERE owner=sample_owners.id)"
                            +" AND NOT EXISTS (SELECT 1 FROM conversation_credit WHERE owner=sample_owners.id)",new Object[]{script});
                    if(lastStatsPrune==0||at-lastStatsPrune>=86400||at<lastStatsPrune)
                        LuaAutoModStatsStorage.prune(db,at);
                    db.setTransactionSuccessful();
                } finally {db.endTransaction();}
                if(lastStatsPrune==0||at-lastStatsPrune>=86400||at<lastStatsPrune)lastStatsPrune=at;
            }
            Map<String,String> values=baseState(db,script).copyValues();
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
            Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,server,instance,node,at,currentEpoch,nodes,null,scope));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot read AutoMod database",failure);}
    }

    /** Stream verified component rows into fixed-size callback statistics. */
    synchronized Snapshot prepareSamples(String script,long revision,String channel,
                                                            String description) throws IOException {
        return prepareSamples(script,revision,channel,description,false);
    }

    synchronized Snapshot prepareSamples(String script,long revision,String channel,
                                           String description,boolean selective) throws IOException {
        if(bufferedCommitUncertain)throw new IOException("AutoMod sample commit outcome is unknown");
        Projection p=pending.get(script);
        if(p==null||p.snapshot.version!=revision||p.sample!=null||
                p.node<=0||
                !p.nodes.contains(p.node)||p.channel==null||channel==null||!p.channel.equals(channel.toLowerCase(Locale.ROOT)))
            throw new IOException("Stale or unverified AutoMod sample request");
        try {
            SQLiteDatabase db=migrated(script,true);
            LuaAutoModSamples.Description d=LuaAutoModSamples.Description.parse(description,p.at);
            Summary summary=new Summary(d,p.at,p.channel,selective);
            String key=sampleKey(script,p);
            SampleCache cached=sampleCache.get(key);
            if(cached==null||p.at-LuaAutoModSamples.TTL<cached.from) {
                List<LuaAutoModSamples.Row> rows=new ArrayList<>();
                for(int offset=0;offset<p.nodes.size();offset+=NODE_BATCH)
                    readSamples(db,script,p,offset,rows,summary);
                for(BufferedSample sample:bufferedSamples) {
                    Projection old=sample.projection;
                    if(script.equals(sample.script)&&p.server.equals(old.server)&&p.instance.equals(old.instance)
                            &&p.epoch==old.epoch&&p.nodes.contains(old.node)) {
                        summary.accept(sample.row);
                        if(rows.size()<=SAMPLE_CACHE_ROWS)rows.add(sample.row);
                    }
                }
                if(rows.size()<=SAMPLE_CACHE_ROWS) {
                    cached=new SampleCache(script,p,rows);
                    cached.incremental.remember(description,summary,rows.size());
                    sampleCache.put(key,cached);
                    while(sampleCache.size()>SAMPLE_CACHE_ENTRIES)
                        sampleCache.remove(sampleCache.keySet().iterator().next());
                }
            } else {
                summary=cached.incremental.prepare(d,p.at,p.channel,selective,description,cached.rows);
            }
            Map<String,String> values=p.snapshot.copyValues();
            values.put(LuaAutoModSamples.RESULT,summary.finish());
            LuaScriptStorage.checkTotal(values);
            Snapshot result=legacy.newSnapshot(values);
            pending.put(script,new Projection(result,p.server,p.instance,p.node,p.at,p.epoch,
                    p.nodes,summary,p.channel));
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot prepare AutoMod samples",failure);}
    }

    private static Cursor nodeQuery(SQLiteDatabase db,String sql,String suffix,String script,String server,
                                    String instance,long epoch,long from,long to,List<Long> nodes,int offset) throws IOException {
        int count=Math.min(NODE_BATCH,nodes.size()-offset);
        String[] args=new String[6+count];
        args[0]=script;args[1]=server;args[2]=instance;
        args[3]=Long.toString(epoch);args[4]=Long.toString(from);args[5]=Long.toString(to);
        for(int i=0;i<count;i++){
            Long node=nodes.get(offset+i);
            if(node==null||node<=0)throw new IOException("Invalid identity node");
            args[i+6]=Long.toString(node);
        }
        return db.rawQuery(sql+"("+String.join(",",java.util.Collections.nCopies(count,"?"))+")"+suffix,args);
    }

    private static void readSamples(SQLiteDatabase db,String script,Projection p,
                                    int offset,List<LuaAutoModSamples.Row> rows,Summary summary) throws IOException {
        try(Cursor c=nodeQuery(db,"SELECT s.at,s.channel,s.slow,s.exact_hash,s.ad_hash,s.flags,s.family,s.form,s.c_talk,s.b_report,s.c_report "
                +"FROM sample_owners o JOIN samples s ON s.owner=o.id WHERE o.script=? AND o.server=? AND o.instance=? AND o.epoch=? AND s.at>=? AND s.at<=? AND o.node IN ",
                "",script,p.server,p.instance,p.epoch,p.at-LuaAutoModSamples.TTL,Long.MAX_VALUE,p.nodes,offset)) {
            while(c.moveToNext()) {
                LuaAutoModSamples.Row row=new LuaAutoModSamples.Row(c.getLong(0),c.getString(1),
                    c.getInt(2)!=0,c.getLong(3),c.getLong(4),c.getInt(5),c.getInt(6),c.getInt(7),
                    c.getInt(8)!=0,c.getInt(9)!=0,c.getInt(10)!=0);
                summary.accept(row);
                if(rows.size()<=SAMPLE_CACHE_ROWS)rows.add(row);
            }
        }
    }

    private static void writeSample(SQLiteDatabase db,String script,Projection p,LuaAutoModSamples.Row row) {
        if(!row.useful())return;
        db.execSQL("INSERT OR IGNORE INTO sample_owners(script,server,instance,node,epoch) VALUES(?,?,?,?,?)",
                new Object[]{script,p.server,p.instance,p.node,p.epoch});
        // Missing owner fails the NOT NULL constraint and rolls back the event.
        db.execSQL("INSERT INTO samples(owner,at,channel,slow,exact_hash,ad_hash,flags,family,form,c_talk,b_report,c_report)"
                +" VALUES((SELECT id FROM sample_owners WHERE script=? AND server=? AND instance=? AND node=? AND epoch=?),?,?,?,?,?,?,?,?,?,?,?)",
                new Object[]{script,p.server,p.instance,p.node,p.epoch,row.at,row.channel,row.slow?1:0,
                        row.exact,row.ad,row.flags,row.family,row.form,row.cTalk?1:0,row.bReport?1:0,row.cReport?1:0});
    }

    private static boolean inboxAcked(SQLiteDatabase db,String script,String source) {
        try(Cursor c=db.rawQuery("SELECT 1 FROM inbox_acks WHERE script=? AND source=?",
                new String[]{script,source})) {return c.moveToFirst();}
    }

    private static void claimReceipt(SQLiteDatabase db,String script,String source) throws IOException {
        if(source==null)return;
        if(source.isEmpty()||inboxAcked(db,script,source))throw new IOException("Invalid or committed inbox receipt");
        db.execSQL("INSERT INTO inbox_acks(script,source) VALUES(?,?)",new Object[]{script,source});
    }

    synchronized void acknowledgeInbox(String script,String source) throws IOException {
        SQLiteDatabase db=getWritableDatabase();
        if(!inboxAcked(db,script,source))claimReceipt(db,script,source);
    }

    synchronized boolean inboxAcked(String script,String source) {
        Set<String> buffered=bufferedReceipts.get(script);
        return source!=null && ((buffered!=null && buffered.contains(source)) || inboxAcked(getReadableDatabase(),script,source));
    }

    /** Called only after the matching FIFO row has been durably removed. */
    synchronized void retireInboxReceipt(String script,String source) {
        if(source!=null && !source.isEmpty())
            retiredReceipts.computeIfAbsent(script,k->new HashSet<>()).add(source);
    }

    /** With both spools empty and no active callbacks, orphan receipts cannot be replayed. */
    synchronized void clearReceiptsWhenInboxEmpty() {
        if(file.exists()) {
            SQLiteDatabase db=getWritableDatabase();
            try(Cursor c=db.rawQuery("SELECT 1 FROM inbox_acks LIMIT 1",null)) {
                if(c.moveToFirst())db.delete("inbox_acks",null,null);
            }
        }
        bufferedReceipts.clear();
        retiredReceipts.clear();
    }

    /** Persist in order; an uncertain commit is never replayed automatically. */
    synchronized void flushBufferedSamples() throws IOException {
        if(bufferedSamples.isEmpty()&&bufferedReceipts.isEmpty()&&retiredReceipts.isEmpty())return;
        if(bufferedCommitUncertain)throw new IOException("Previous AutoMod sample commit outcome is unknown");
        boolean commitRequested=false;
        try {
            SQLiteDatabase db=getWritableDatabase();
            db.beginTransaction();
            try {
                for(BufferedSample sample:bufferedSamples)writeSample(db,sample.script,sample.projection,sample.row);
                for(Map.Entry<String,Set<String>> receipt:bufferedReceipts.entrySet())
                    for(String source:receipt.getValue()) {
                        Set<String> retired=retiredReceipts.get(receipt.getKey());
                        if(retired==null || !retired.contains(source))
                            db.execSQL("INSERT OR IGNORE INTO inbox_acks(script,source) VALUES(?,?)",
                                    new Object[]{receipt.getKey(),source});
                    }
                for(Map.Entry<String,Set<String>> receipt:retiredReceipts.entrySet())
                    for(String source:receipt.getValue())
                        db.delete("inbox_acks","script=? AND source=?",new String[]{receipt.getKey(),source});
                db.setTransactionSuccessful();
                commitRequested=true;
            } finally {db.endTransaction();}
            flushedCount+=bufferedSamples.size();flushTransactions++;
            bufferedSamples.clear();bufferedReceipts.clear();retiredReceipts.clear();
        } catch(RuntimeException failure) {
            if(commitRequested)bufferedCommitUncertain=true;
            throw new IOException("Cannot flush AutoMod samples",failure);
        }
    }

    synchronized boolean hasBufferedSamples() {return !bufferedSamples.isEmpty()||!bufferedReceipts.isEmpty()||!retiredReceipts.isEmpty();}

    /** Each receipt is committed with its decision; pending sources remain distinct. */
    synchronized boolean commit(String script,long revision,List<String> actions,String source) throws IOException {
        Projection p=pending.get(script);
        if(p==null||p.snapshot.version!=revision)throw new IOException("Stale AutoMod storage revision");
        pending.remove(script);
        validateActions(actions);
        // Only a completed observation without an infraction or other side effect may be deferred.
        if(source!=null && !source.isEmpty() && p.sample!=null && actions.size()==3
                && "store".equals(actions.get(0)) && LuaAutoModSamples.DONE.equals(actions.get(1))) {
            LuaAutoModSamples.Row sample=p.sample.record(actions.get(2));
            if(inboxAcked(script,source))throw new IOException("Invalid or committed inbox receipt");
            if(bufferedSamples.size()>=BUFFERED_SAMPLE_LIMIT)flushBufferedSamples();
            if(sample.useful())bufferedSamples.add(new BufferedSample(script,p,sample));
            bufferedReceipts.computeIfAbsent(script,k->new HashSet<>()).add(source);
            bufferedCount++;
            updateSampleCaches(script,p,sample);
            return sample.useful();
        }
        // Sanctions and configuration changes remain durable before effects are sent.
        flushBufferedSamples();
        try {
            SQLiteDatabase db=migrated(script,true);
            LuaAutoModSamples.Row committedSample=null;
            boolean result;
            db.beginTransaction();
            try {
                claimReceipt(db,script,source);
                // Read generic settings only for a generic mutation.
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
                            before=baseState(db,script).copyValues();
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
                db.setTransactionSuccessful();
                committedSample=completedSample;
                result=changed;
            }finally{db.endTransaction();}
            immediateTransactions++;
            updateSampleCaches(script,p,committedSample);
            return result;
        }catch(RuntimeException failure){throw new IOException("Cannot commit AutoMod database",failure);}
    }

    /** Native node references are local, not portable with script backups. */
    synchronized Map<String,String> portable(String script) throws IOException {
        try{
            Map<String,String> values=baseState(migrated(script,true),script).copyValues();
            values.remove("h.epoch");
            return values;
        }
        catch(RuntimeException failure){throw new IOException("Cannot export AutoMod settings",failure);}
    }

    synchronized void exportConfig(String script,OutputStream out) throws IOException {
        LuaAutoModConfigStorage.write(migrated(script,true),script,out);
    }

    synchronized void restoreConfig(String script,InputStream in) throws IOException {restoreTable(script,in,true);}

    synchronized void restoreConfigMerged(String script,InputStream in) throws IOException {restoreTable(script,in,true,false);}

    synchronized void exportStats(String script,OutputStream out) throws IOException {
        LuaAutoModStatsStorage.write(migrated(script,true),script,out);
    }

    synchronized void restoreStats(String script,InputStream in) throws IOException {restoreTable(script,in,false);}
    private void restoreTable(String script,InputStream in,boolean config) throws IOException {
        restoreTable(script,in,config,true);
    }
    private void restoreTable(String script,InputStream in,boolean config,boolean replace) throws IOException {
        flushBufferedSamples();
        pending.remove(script);
        SQLiteDatabase db=migrated(script,true);
        db.beginTransaction();
        try{
            if(config){
                if(replace)for(String table:LuaAutoModConfigStorage.TABLES)db.delete(table,"script=?",new String[]{script});
                LuaAutoModConfigStorage.read(db,script,in);
            }else LuaAutoModStatsStorage.read(db,script,in);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    synchronized void remove(String script) {
        bufferedSamples.removeIf(sample->sample.script.equals(script));bufferedReceipts.remove(script);retiredReceipts.remove(script);
        pending.remove(script);baseStates.remove(script);
        stateMigrated.remove(script);sampleCache.clear();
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
        bufferedSamples.clear();bufferedReceipts.clear();retiredReceipts.clear();
        pending.clear();baseStates.clear();
        stateMigrated.clear();sampleCache.clear();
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
