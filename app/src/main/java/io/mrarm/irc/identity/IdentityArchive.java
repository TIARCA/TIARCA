package io.mrarm.irc.identity;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy;
import io.mrarm.irc.identity.IdentityRecognition.Event;
import io.mrarm.irc.identity.IdentityRecognition.Sample;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Single-writer IEv2 identity store and its native archive transfer boundary. */
public final class IdentityArchive {
    public static final int SCHEMA_VERSION=26;
    static final int BATCH_LIMIT=512;
    private static final long DAY_MS=86_400_000L;
    private static final String FILE_NAME="irc-identities.db";
    private static IdentityArchive instance;
    private static final AtomicLong generation=new AtomicLong();
    private static final AtomicLong moderationRevision=new AtomicLong();
    private static final AtomicLong perfDeadline=new AtomicLong(),perfCpu=new AtomicLong(),perfCalls=new AtomicLong();
    private static final ThreadLocal<Boolean> perfInside=new ThreadLocal<>();
    private final Context context;
    private final File file;
    private final Store store;
    private String archiveInstance;
    private long lastPrune;

    public static void startPerformanceWindow(){perfDeadline.set(android.os.SystemClock.elapsedRealtime()+70_000L);}
    static long beginCpu(){
        long until=perfDeadline.get();if(until==0)return -1;
        if(android.os.SystemClock.elapsedRealtime()>until){perfDeadline.compareAndSet(until,0);return -1;}
        if(perfInside.get()!=null)return -1;
        long start=android.os.Debug.threadCpuTimeNanos();if(start>=0)perfInside.set(Boolean.TRUE);return start;
    }
    static void endCpu(long start){
        if(start<0)return;long elapsed=android.os.Debug.threadCpuTimeNanos()-start;perfInside.remove();
        if(elapsed>=0){perfCpu.addAndGet(elapsed);perfCalls.incrementAndGet();}
    }
    public static long[] performanceStats(Context context){return new long[]{perfCpu.get(),perfCalls.get(),0,0,0,0,0,0,0,0};}
    public static long generation(){return generation.get();}
    public static void invalidatePending(){generation.incrementAndGet();}
    public static long moderationRevision(){return moderationRevision.get();}
    static void invalidateModerationEvidence(){moderationRevision.incrementAndGet();}
    private static String str(long value){return Long.toString(value);}

    public synchronized String archiveInstance(){
        if(!file.exists())return null;
        if(archiveInstance==null)try(Cursor c=store.getReadableDatabase().rawQuery(
                "SELECT instance FROM ie2_metadata WHERE id=1",null)){
            if(!c.moveToFirst())throw new IllegalStateException("Missing IEv2 archive namespace");
            archiveInstance=c.getString(0);
        }
        return archiveInstance;
    }
    public static synchronized IdentityArchive get(Context context){
        Context app=context.getApplicationContext();
        if(instance!=null&&instance.context!=app){instance.close();instance=null;}
        if(instance==null)instance=new IdentityArchive(app);
        return instance;
    }
    public static boolean exists(Context context){return new File(context.getApplicationContext().getNoBackupFilesDir(),FILE_NAME).exists();}
    IdentityArchive(Context context){this.context=context.getApplicationContext();file=new File(this.context.getNoBackupFilesDir(),FILE_NAME);store=new Store(this.context,file.getAbsolutePath());}

    public enum SearchField { NICK, IDENT, HOST, ACCOUNT, ALL }
    public static final class ConsolidatedValue {
        public final int type;public final String value;public final long lastSeen;
        ConsolidatedValue(int type,String value,long lastSeen){this.type=type;this.value=value;this.lastSeen=lastSeen;}
    }
    public static final class ConsolidatedSnapshot {
        public final long id,lastSeen;public final String network;public final List<ConsolidatedValue> values;
        ConsolidatedSnapshot(long id,long lastSeen,String network,List<ConsolidatedValue> values){this.id=id;this.lastSeen=lastSeen;this.network=network;this.values=Collections.unmodifiableList(values);}
        public String value(int type){for(ConsolidatedValue v:values)if(v.type==type)return v.value;return "";}
    }
    public static final class ConsolidatedSearch {
        public final List<ConsolidatedSnapshot> identities;public final boolean more;
        ConsolidatedSearch(List<ConsolidatedSnapshot> identities,boolean more){this.identities=identities;this.more=more;}
    }

    public boolean recordRecognitionBatch(List<Event> events,long expectedGeneration){
        if(!IdentityArchiveSettings.isEnabled(context))return false;
        return recordRecognitionLocked(events,expectedGeneration);
    }
    public boolean recordLiveRecognition(Event event,long expectedGeneration){
        return recordRecognitionLocked(Collections.singletonList(event),expectedGeneration);
    }
    private boolean recordRecognitionLocked(List<Event> events,long expectedGeneration){
        long waitStarted=android.os.SystemClock.elapsedRealtime();
        synchronized(this) {
            long monitorWait=android.os.SystemClock.elapsedRealtime()-waitStarted;
            return recordRecognition(events,expectedGeneration,monitorWait);
        }
    }
    private boolean recordRecognition(List<Event> events,long expectedGeneration,long monitorWait){
        long cpu=beginCpu();
        long operationStarted=android.os.SystemClock.elapsedRealtime();
        long dbOpenMs=0,beginTransactionMs=0,observeMs=0,commitMs=0;
        try{
            if(expectedGeneration!=generation())return false;
            if(events.size()>BATCH_LIMIT)throw new IllegalArgumentException("Batch too large");
            long phaseStarted=android.os.SystemClock.elapsedRealtime();
            SQLiteDatabase db=store.getWritableDatabase();
            dbOpenMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
            phaseStarted=android.os.SystemClock.elapsedRealtime();
            db.beginTransaction();
            beginTransactionMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
            try{
                long cutoff=System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
                phaseStarted=android.os.SystemClock.elapsedRealtime();
                for(Event event:events)IdentityArchiveV2Store.observeEvent(db,event,cutoff);
                observeMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
                db.setTransactionSuccessful();
            }finally{
                phaseStarted=android.os.SystemClock.elapsedRealtime();
                db.endTransaction();
                commitMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
            }
            return true;
        }finally{
            endCpu(cpu);
            long total=android.os.SystemClock.elapsedRealtime()-operationStarted;
            if(total>=500||monitorWait>=500) {
                final long allMs=total,waitMs=monitorWait,openMs=dbOpenMs,beginMs=beginTransactionMs;
                final long workMs=observeMs,endMs=commitMs;
                final int count=events.size();
                io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->"phase=identity_batch_timing events="+count+
                        " monitor_wait_ms="+waitMs+" database_open_ms="+openMs+
                        " begin_transaction_ms="+beginMs+
                        " observe_ms="+workMs+" commit_ms="+endMs+" operation_ms="+allMs,null);
            }
        }
    }

    public synchronized long findConsolidatedIdentity(Sample sample,long now) {
        if(!file.exists())return 0;
        return IdentityArchiveV2Store.find(store.getReadableDatabase(),sample,
                now-IdentityArchiveSettings.retentionDays(context)*DAY_MS);
    }

    synchronized Set<String> consolidatedOwnerAliases(long identity) {
        if(identity<=0||!file.exists())return Collections.emptySet();
        return new LinkedHashSet<>(IdentityArchiveV2Store.ownerAliases(
                store.getReadableDatabase(),IdentityArchiveV2Store.canonical(store.getReadableDatabase(),identity),
                archiveInstance()));
    }

    public synchronized long canonicalConsolidatedIdentity(long identity) {
        if(identity<=0||!file.exists())return 0;
        return IdentityArchiveV2Store.canonical(store.getReadableDatabase(),identity);
    }

    public synchronized boolean hasConsolidatedIdentity(long identity) {
        if(identity<=0||!file.exists())return false;
        SQLiteDatabase db=store.getReadableDatabase();
        identity=IdentityArchiveV2Store.canonical(db,identity);
        try(Cursor c=db.rawQuery("SELECT 1 FROM ie2_identities WHERE id=?",new String[]{str(identity)}))
            {return c.moveToFirst();}
    }

    public synchronized long consolidatedIdentityForOwner(String owner) {
        if(owner==null||!file.exists())return 0;
        String instance=archiveInstance();
        if(instance==null||!owner.startsWith(instance+"/"))return 0;
        String prefix=instance+"/identity/";
        if(owner.startsWith(prefix))try {
            long id=Long.parseLong(owner.substring(prefix.length()));
            id=canonicalConsolidatedIdentity(id);
            return hasConsolidatedIdentity(id)?id:0;
        } catch(NumberFormatException ignored) {return 0;}
        return 0;
    }

    public synchronized List<ConsolidatedValue> consolidatedValues(long identity) {
        List<ConsolidatedValue> result=new ArrayList<>();
        if(identity<=0||!file.exists())return result;
        SQLiteDatabase db=store.getReadableDatabase();
        identity=IdentityArchiveV2Store.canonical(db,identity);
        String cutoff=str(Math.max(0,(System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*DAY_MS)/1000L));
        String sql="SELECT type,value,max(last_seen) FROM ("
                +"SELECT v.type type,a.value value,v.last_seen last_seen FROM ie2_identity_values v JOIN ie2_atoms a ON a.id=v.value_id WHERE v.identity_id=? AND v.last_seen>=? UNION ALL "
                +"SELECT 1,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 WHERE k.identity_id=? AND k.kind IN(3,4,5) AND k.last_seen>=? UNION ALL "
                +"SELECT 2,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p3 WHERE k.identity_id=? AND k.kind=3 AND k.last_seen>=? UNION ALL "
                +"SELECT 2,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 WHERE k.identity_id=? AND k.kind=7 AND k.last_seen>=? UNION ALL "
                +"SELECT 2,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p1 WHERE k.identity_id=? AND k.kind IN(8,9) AND k.last_seen>=? UNION ALL "
                +"SELECT 3,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p1 WHERE k.identity_id=? AND k.kind=7 AND k.last_seen>=? UNION ALL "
                +"SELECT 4,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 WHERE k.identity_id=? AND k.kind=1 AND k.last_seen>=? UNION ALL "
                +"SELECT 6,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p3 WHERE k.identity_id=? AND k.kind=4 AND k.last_seen>=? UNION ALL "
                +"SELECT 6,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 WHERE k.identity_id=? AND k.kind=8 AND k.last_seen>=? UNION ALL "
                +"SELECT 7,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p3 WHERE k.identity_id=? AND k.kind=5 AND k.last_seen>=? UNION ALL "
                +"SELECT 7,a.value,k.last_seen FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 WHERE k.identity_id=? AND k.kind=9 AND k.last_seen>=?) GROUP BY type,value ORDER BY type,value";
        String[] args=new String[22];
        args[0]=str(identity);args[1]=cutoff;
        for(int i=2;i<args.length;i+=2){args[i]=str(identity);args[i+1]=cutoff;}
        try(Cursor c=db.rawQuery(sql,args)) {
            while(c.moveToNext())result.add(new ConsolidatedValue(c.getInt(0),c.getString(1),c.getLong(2)));
        }
        return result;
    }

    public synchronized String consolidatedNetworkName(long identity) {
        if(identity<=0||!file.exists())return null;
        SQLiteDatabase db=store.getReadableDatabase();
        identity=IdentityArchiveV2Store.canonical(db,identity);
        try(Cursor c=db.rawQuery("SELECT n.name FROM ie2_identities i JOIN ie2_networks n ON n.id=i.network_id WHERE i.id=?",
                new String[]{str(identity)})) {return c.moveToFirst()?c.getString(0):null;}
    }

    public synchronized ConsolidatedSnapshot readConsolidatedIdentity(long identity) {
        if(identity<=0||!file.exists())return null;
        SQLiteDatabase db=store.getReadableDatabase();identity=IdentityArchiveV2Store.canonical(db,identity);
        String net;long last;
        try(Cursor c=db.rawQuery("SELECT n.name,max(k.last_seen) FROM ie2_identities i JOIN ie2_networks n ON n.id=i.network_id "
                +"JOIN ie2_recognition_keys k ON k.identity_id=i.id WHERE i.id=? AND k.last_seen>=? GROUP BY i.id,n.name",
                new String[]{str(identity),str(Math.max(0,(System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*DAY_MS)/1000L))})) {
            if(!c.moveToFirst())return null;net=c.getString(0);last=c.getLong(1);
        }
        return new ConsolidatedSnapshot(identity,last,net,consolidatedValues(identity));
    }

    public synchronized ConsolidatedSearch searchConsolidated(String network,SearchField field,String query,
            boolean exact,int offset,int limit) {
        List<ConsolidatedSnapshot> result=new ArrayList<>();
        if(!file.exists()||query==null||query.isEmpty()||offset<0||limit<1||limit>200)
            return new ConsolidatedSearch(result,false);
        SQLiteDatabase db=store.getReadableDatabase();
        String cutoff=str(Math.max(0,(System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*DAY_MS)/1000L));
        List<Long> ids=new ArrayList<>();
        String networkClause=network==null?"":"n.name=? AND ";
        String[] networkArgs=network==null?new String[]{cutoff}:new String[]{network,cutoff};
        try(Cursor c=db.rawQuery("SELECT i.id FROM ie2_identities i JOIN ie2_networks n ON n.id=i.network_id "
                +"WHERE "+networkClause+"EXISTS(SELECT 1 FROM ie2_recognition_keys k WHERE k.identity_id=i.id AND k.last_seen>=?)"
                +" ORDER BY (SELECT max(last_seen) FROM ie2_recognition_keys k WHERE k.identity_id=i.id) DESC,i.id",
                networkArgs)) {while(c.moveToNext())ids.add(c.getLong(0));}
        java.util.regex.Pattern wildcard=null;
        if(!exact&&(query.indexOf('*')>=0||query.indexOf('?')>=0)) {
            StringBuilder regex=new StringBuilder("^");
            for(char ch:query.toLowerCase(java.util.Locale.ROOT).toCharArray())
                if(ch=='*')regex.append(".*");else if(ch=='?')regex.append('.');else regex.append(java.util.regex.Pattern.quote(Character.toString(ch)));
            wildcard=java.util.regex.Pattern.compile(regex.append('$').toString(),java.util.regex.Pattern.DOTALL);
        }
        String q=query.toLowerCase(java.util.Locale.ROOT);boolean more=false;int matched=0;
        for(long id:ids) {
            ConsolidatedSnapshot snapshot=readConsolidatedIdentity(id);if(snapshot==null)continue;
            boolean hit=false;
            for(ConsolidatedValue value:snapshot.values) {
                if(field!=SearchField.ALL&&!matchesField(field,value.type))continue;
                String candidate=value.value.toLowerCase(java.util.Locale.ROOT);
                if(exact?candidate.equals(q):wildcard!=null?wildcard.matcher(candidate).matches():candidate.contains(q)) {hit=true;break;}
            }
            if(!hit)continue;
            if(matched++<offset)continue;
            if(result.size()==limit){more=true;break;}
            result.add(snapshot);
        }
        return new ConsolidatedSearch(result,more);
    }

    private static boolean matchesField(SearchField field,int type) {
        switch(field) {
            case NICK:return type==IdentityArchiveV2Schema.VALUE_NICK;
            case IDENT:return type==IdentityArchiveV2Schema.VALUE_IDENT;
            case HOST:return type==IdentityArchiveV2Schema.VALUE_HOST;
            case ACCOUNT:return type==IdentityArchiveV2Schema.VALUE_ACCOUNT;
            default:return true;
        }
    }

    public synchronized boolean removeConsolidatedValue(long identity,int type,String value) {
        if(identity<=0||value==null||!file.exists())return false;
        SQLiteDatabase db=store.getWritableDatabase();
        db.beginTransaction();
        try {
            boolean removed=IdentityArchiveV2Store.removeValue(db,identity,type,value);
            db.setTransactionSuccessful();
            return removed;
        } finally {db.endTransaction();}
    }

    public synchronized Set<String> pendingPvtCleanupOwners() {
        Set<String> result=new LinkedHashSet<>();
        if(!file.exists())return result;
        try(Cursor c=store.getReadableDatabase().rawQuery(
                "SELECT owner FROM ie2_pending_pvt_cleanup ORDER BY owner",null)) {
            while(c.moveToNext())result.add(c.getString(0));
        }
        return result;
    }

    public synchronized void completePvtCleanup(Collection<String> owners) {
        if(owners==null||owners.isEmpty()||!file.exists())return;
        SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();
        try {
            for(String owner:owners)db.delete("ie2_pending_pvt_cleanup","owner=?",new String[]{owner});
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    public synchronized long ensureConsolidatedObservation(Sample sample,long expectedGeneration) {
        if(expectedGeneration!=generation()||sample==null||!sample.valid()||IdentityRecognition.keys(sample).isEmpty())return 0;
        if(!recordLiveRecognition(new Event(sample),expectedGeneration))return 0;
        return findConsolidatedIdentity(sample,sample.at);
    }

    synchronized long liveColorId(Sample s,long g) {
        long cpu=beginCpu();
        try{
        if(g!=generation()||!s.valid()||s.sessionScope.isEmpty())return 0;
        long identity=findConsolidatedIdentity(s,s.at);
        if(identity<=0)identity=ensureConsolidatedObservation(s,g);
        return identity<=0?0:canonicalConsolidatedIdentity(identity);
        }finally{endCpu(cpu);}
    }

    synchronized boolean linkPrivateSession(String server,String session,String owner) {
        if(server==null||session==null||!session.startsWith("session/")||session.length()==8)return false;
        long identity=consolidatedIdentityForOwner(owner);if(identity<=0)return false;
        SQLiteDatabase db=store.getWritableDatabase();
        db.execSQL("INSERT OR REPLACE INTO ie2_session_owners(server,session,owner) VALUES(?,?,?)",
                new Object[]{server,session,archiveInstance()+"/identity/"+identity});
        invalidateModerationEvidence();
        return true;
    }

    synchronized String privateSessionTarget(String session) {
        if(!file.exists())return null;
        try(Cursor c=store.getReadableDatabase().rawQuery(
                "SELECT owner FROM ie2_session_owners WHERE session=? ORDER BY server LIMIT 1",new String[]{session})) {
            return c.moveToFirst()?c.getString(0):null;
        }
    }

    synchronized PrivateHistoryScope withPrivateSessions(PrivateHistoryScope scope) {
        if(!file.exists())return scope;
        Set<String> owners=new LinkedHashSet<>(scope.visibleOwners);
        SQLiteDatabase db=store.getReadableDatabase();
        for(int i=0;i<scope.visibleOwners.size();i+=128) {
            List<String> batch=scope.visibleOwners.subList(i,Math.min(i+128,scope.visibleOwners.size()));
            try(Cursor c=db.rawQuery("SELECT session FROM ie2_session_owners WHERE owner IN("
                    +String.join(",",Collections.nCopies(batch.size(),"?"))+")",batch.toArray(new String[0]))) {
                while(c.moveToNext())owners.add(c.getString(0));
            }
        }
        return new PrivateHistoryScope(scope.owner,owners,scope.colorId);
    }

    public void maintain(long now,boolean force){maintain(now,force,force);}

    public synchronized void maintain(long now,boolean force,boolean compact) {
        long maintenanceStarted=android.os.SystemClock.elapsedRealtime();
        long pruneMs=0,limitTrimMs=0,compactMs=0;
        try(io.mrarm.irc.config.RestoreSafety.Maintenance lease=
                    io.mrarm.irc.config.RestoreSafety.tryMaintenance(context)) {
            if(lease==null)return;
            if(now<=0)throw new IllegalArgumentException("Invalid timestamp");
            if(!file.exists()||(!force&&lastPrune!=0&&now>=lastPrune&&now-lastPrune<DAY_MS))return;
            int days=IdentityArchiveSettings.retentionDays(context),expiry=IdentityArchiveSettings.expiryDays(context);
            if(expiry>0)days=Math.min(days,expiry);
            long cutoff=Math.max(0,now-days*DAY_MS);
            SQLiteDatabase db=store.getWritableDatabase();db.beginTransaction();
            try {
                long phaseStarted=android.os.SystemClock.elapsedRealtime();
                IdentityArchiveV2Store.prune(db,cutoff);
                pruneMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
                phaseStarted=android.os.SystemClock.elapsedRealtime();
                long limit=(long)IdentityArchiveSettings.sizeLimitMb(context)*1024*1024;
                if(limit>0)for(int pass=0;pass<16&&SQLiteCompactionPolicy.occupiedBytes(db)>limit;pass++) {
                    long oldest;
                    try(Cursor c=db.rawQuery("SELECT min(last_seen) FROM ie2_recognition_keys",null)) {
                        if(!c.moveToFirst()||c.isNull(0))break;oldest=c.getLong(0);
                    }
                    if(oldest==Long.MAX_VALUE)break;
                    IdentityArchiveV2Store.prune(db,(oldest+1)*1000L);
                }
                limitTrimMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            if(compact)try{
                long phaseStarted=android.os.SystemClock.elapsedRealtime();
                if(SQLiteCompactionPolicy.shouldCompact(db))db.execSQL("VACUUM");
                compactMs=android.os.SystemClock.elapsedRealtime()-phaseStarted;
            }
            catch(android.database.sqlite.SQLiteException error){Log.w("IdentityArchive","Compaction deferred",error);}
            lastPrune=now;
        } finally {
            long total=android.os.SystemClock.elapsedRealtime()-maintenanceStarted;
            if(total>=500) {
                final long allMs=total,prunedMs=pruneMs,trimmedMs=limitTrimMs,vacuumMs=compactMs;
                io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->"phase=identity_maintenance operation_ms="+
                        allMs+" prune_ms="+prunedMs+" size_trim_ms="+trimmedMs+
                        " compact_ms="+vacuumMs+" force="+force+" compact="+compact,null);
            }
        }
    }

    public synchronized String[] historicalAppearance(Sample s,long from,long to,boolean color){
        if(!s.valid()||!file.exists()||from!=to||from>s.at||to<s.at||from<System.currentTimeMillis()
                -IdentityArchiveSettings.retentionDays(context)*DAY_MS)return null;
        SQLiteDatabase db=store.getReadableDatabase();
        long identity=IdentityArchiveV2Store.findDuring(db,s,from,to);
        if(identity<=0)return null;
        long colorId=color?IdentityArchiveV2Store.canonical(db,identity):0;
        return new String[]{null,colorId==0?null:Long.toString(colorId)};
    }

    public String[] historicalAppearance(Sample s,long from,long to){return historicalAppearance(s,from,to,true);}

    public synchronized void snapshotTo(File destination) throws java.io.IOException {
        if(destination==null||!file.isFile())throw new java.io.IOException("Identity archive does not exist");
        if(destination.getCanonicalFile().equals(file.getCanonicalFile()))
            throw new java.io.IOException("Snapshot destination is the live archive");
        SQLiteDatabase source=store.getWritableDatabase();
        if(source.inTransaction())throw new java.io.IOException("Identity archive transaction is active");
        if(source.isWriteAheadLoggingEnabled())try(Cursor checkpoint=source.rawQuery("PRAGMA wal_checkpoint(FULL)",null)) {
            if(!checkpoint.moveToFirst()||checkpoint.getInt(0)!=0||checkpoint.getInt(1)!=checkpoint.getInt(2))
                throw new java.io.IOException("Identity archive checkpoint is incomplete");
        } catch(android.database.sqlite.SQLiteException error){throw new java.io.IOException("Identity archive checkpoint failed",error);}
        SQLiteDatabase out=null;
        try {
            if(destination.exists()&&!destination.delete())throw new java.io.IOException("Cannot replace export staging file");
            out=SQLiteDatabase.openOrCreateDatabase(destination,null);
            try(Cursor journal=out.rawQuery("PRAGMA journal_mode=DELETE",null)){if(!journal.moveToFirst()
                    ||!"delete".equalsIgnoreCase(journal.getString(0)))throw new java.io.IOException("Unable to prepare export staging file");}
            IdentityArchiveV2Schema.create(out);
            out.execSQL("ATTACH DATABASE ? AS live",new Object[]{file.getPath()});
            try {
                out.beginTransaction();
                try {
                    out.execSQL("DELETE FROM ie2_metadata");
                    out.execSQL("INSERT INTO ie2_metadata SELECT * FROM live.ie2_metadata");
                    out.execSQL("INSERT OR IGNORE INTO ie2_atoms SELECT * FROM live.ie2_atoms WHERE id<>0");
                    for(String table:new String[]{"ie2_networks","ie2_identities","ie2_recognition_keys",
                            "ie2_identity_values","ie2_merge_journal","ie2_pending_pvt_cleanup","ie2_session_owners"})
                        out.execSQL("INSERT INTO "+table+" SELECT * FROM live."+table);
                    out.setVersion(IdentityArchiveV2Schema.VERSION);
                    out.setTransactionSuccessful();
                } finally {out.endTransaction();}
            } finally {out.execSQL("DETACH DATABASE live");}
            out.close();out=null;
            try(java.io.RandomAccessFile sync=new java.io.RandomAccessFile(destination,"rw")){sync.getFD().sync();}
            IdentityArchiveImport.validate(destination);
        } catch(android.database.SQLException error){throw new java.io.IOException("Unable to create native IEv2 snapshot",error);}
        finally {if(out!=null)out.close();}
    }

    public synchronized void replaceFrom(File staged,Set<String> historyOwners) throws java.io.IOException {
        replaceFrom(staged,historyOwners,historyOwners);
    }

    public synchronized void replaceFrom(File staged,Set<String> localHistoryOwners,
            Set<String> allHistoryOwners) throws java.io.IOException {
        if(!IdentityArchiveImport.importing())throw new java.io.IOException("Import guard is not active");
        validateReplacement(staged,localHistoryOwners,allHistoryOwners);
        String archiveRoot=file.getParentFile().getCanonicalPath()+File.separator;
        if(!staged.getCanonicalPath().startsWith(archiveRoot)
                ||staged.getCanonicalFile().equals(file.getCanonicalFile()))
            throw new java.io.IOException("Invalid archive staging location");
        io.mrarm.irc.config.RestoreSafety.Maintenance lease=null;
        if(!io.mrarm.irc.config.RestoreSafety.ownedByCurrentThread()) {
            lease=io.mrarm.irc.config.RestoreSafety.tryMaintenance(context);
            if(lease==null)throw new java.io.IOException("Restore or maintenance is active");
        }
        try {
            SQLiteDatabase db=store.getWritableDatabase();
            invalidatePending();
            try {
                db.execSQL("ATTACH DATABASE ? AS staged",new Object[]{staged.getPath()});
                try {
                    db.beginTransaction();
                    try {
                        db.delete("ie2_recognition_keys",null,null);
                        db.delete("ie2_identity_values",null,null);
                        db.delete("ie2_merge_journal",null,null);
                        db.delete("ie2_pending_pvt_cleanup",null,null);
                        db.delete("ie2_session_owners",null,null);
                        db.delete("ie2_identities",null,null);
                        db.delete("ie2_networks",null,null);
                        db.delete("ie2_atoms","id<>0",null);
                        db.delete("ie2_metadata",null,null);
                        db.execSQL("INSERT INTO ie2_metadata SELECT * FROM staged.ie2_metadata");
                        db.execSQL("INSERT OR IGNORE INTO ie2_atoms SELECT * FROM staged.ie2_atoms WHERE id<>0");
                        for(String table:new String[]{"ie2_networks","ie2_identities","ie2_recognition_keys",
                                "ie2_identity_values","ie2_merge_journal","ie2_pending_pvt_cleanup","ie2_session_owners"})
                            db.execSQL("INSERT INTO "+table+" SELECT * FROM staged."+table);
                        db.setTransactionSuccessful();
                    } finally {db.endTransaction();}
                } finally {db.execSQL("DETACH DATABASE staged");}
            } catch(android.database.SQLException error){throw new java.io.IOException("Atomic IEv2 replacement failed",error);}
            finally {invalidatePending();archiveInstance=null;lastPrune=0;}
        } finally {if(lease!=null)lease.close();}
    }

    /** Validate the current archive before an additive PVT restore. Owner strings
     * remain opaque here: a stale owner is already orphaned and this operation
     * does not replace the identity data that could make a valid owner unreachable. */
    public synchronized void validateCurrentHistoryOwners(Set<String> owners) throws java.io.IOException {
        if(owners==null)throw new java.io.IOException("Private history owner inventory is required");
        // A clean install may have histories but no identity archive yet. An
        // additive PVT restore leaves every owner token untouched in either
        // case; validate an existing archive, but do not require one to exist.
        if(file.isFile()&&file.length()>0)IdentityArchiveImport.validate(file);
    }

    /** Preflight an archive replacement before any other selected backup category is changed. */
    public synchronized void validateReplacement(File staged,Set<String> historyOwners)
            throws java.io.IOException {
        validateReplacement(staged,historyOwners,historyOwners);
    }

    /** Validate owners which stay local separately from owners restored alongside this archive. */
    public synchronized void validateReplacement(File staged,Set<String> localHistoryOwners,
            Set<String> allHistoryOwners) throws java.io.IOException {
        if(localHistoryOwners==null||allHistoryOwners==null)
            throw new java.io.IOException("Private history inventory is required");
        IdentityArchiveImport.validate(staged);
        String local=archiveInstance(),incoming;
        try(SQLiteDatabase stagedDb=SQLiteDatabase.openDatabase(staged.getPath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            Cursor c=stagedDb.rawQuery("SELECT instance FROM ie2_metadata WHERE id=1",null)) {
            if(!c.moveToFirst())throw new java.io.IOException("Missing IEv2 archive identity");
            incoming=c.getString(0);
        }
        String localPrefix=local+"/identity/",incomingPrefix=incoming+"/identity/";
        // Only a reference that is valid in the current archive can become a
        // restore conflict. Older dangling owners are already orphaned; keep
        // them opaque instead of blocking restore or attributing them anew.
        Set<Long> candidateIds=new HashSet<>();
        for(String owner:localHistoryOwners) {
            if(owner==null||!allHistoryOwners.contains(owner)||owner.startsWith("session/")
                    ||!owner.startsWith(localPrefix))continue;
            Long id=parsePersistentOwner(owner,localPrefix);
            if(id!=null)candidateIds.add(id);
        }
        if(candidateIds.isEmpty())return;
        try(SQLiteDatabase localDb=SQLiteDatabase.openDatabase(file.getPath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            SQLiteDatabase incomingDb=SQLiteDatabase.openDatabase(staged.getPath(),null,
                    SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            for(long id:candidateIds) {
                if(canonicalInArchive(localDb,id)!=0
                        &&(!localPrefix.equals(incomingPrefix)||canonicalInArchive(incomingDb,id)==0))
                    throw new IdentityArchiveImport.PrivateHistoryConflict(
                            "RESTORE_WOULD_ORPHAN_LOCAL_HISTORY",
                            "Restore would orphan a locally valid private history owner");
            }
        } catch(android.database.SQLException error){
            throw new java.io.IOException("Cannot compare restored private history owners",error);
        }
        // Owners arriving with restored history can legitimately be stale after
        // an earlier archive reset. They remain byte-for-byte unchanged and are
        // never mapped by nickname or by a coincidentally reused numeric ID.
        // Only current, previously valid local owners above constrain replacement.
    }

    private static Long parsePersistentOwner(String owner,String prefix) {
        try {
            long id=Long.parseLong(owner.substring(prefix.length()));
            return id>0?id:null;
        } catch(NumberFormatException invalid) {return null;}
    }

    private static long canonicalInArchive(SQLiteDatabase db,long identity) {
        long current=identity;
        for(int i=0;i<1024;i++)try(Cursor c=db.rawQuery(
                "SELECT survivor_identity_id FROM ie2_merge_journal WHERE absorbed_identity_id=?",new String[]{str(current)})) {
            if(!c.moveToFirst())break;current=c.getLong(0);
        }
        try(Cursor c=db.rawQuery("SELECT 1 FROM ie2_identities WHERE id=?",new String[]{str(current)}))
            {return c.moveToFirst()?current:0;}
    }

    public static long diskBytes(Context context) {
        return SQLiteCompactionPolicy.diskBytes(
                new File(context.getApplicationContext().getNoBackupFilesDir(),FILE_NAME));
    }

    public synchronized void close() {
        store.close();
        archiveInstance = null;
        lastPrune = 0;
    }

    public synchronized boolean clear() {
        invalidatePending();
        close();
        SQLiteDatabase.deleteDatabase(file);
        boolean removed = !file.exists() && !new File(file.getPath()+"-wal").exists()
                && !new File(file.getPath()+"-shm").exists() && !new File(file.getPath()+"-journal").exists();
        if (!removed) Log.w("IdentityArchive","Archive deletion failed");
        return removed;
    }

    long diskBytes(){return SQLiteCompactionPolicy.diskBytes(file);}

    private static final class Store extends SQLiteOpenHelper {
        Store(Context context,String path){super(context,path,null,SCHEMA_VERSION);}
        @Override public void onConfigure(SQLiteDatabase db){db.setForeignKeyConstraintsEnabled(true);}
        @Override public void onCreate(SQLiteDatabase db){
            long started=android.os.SystemClock.elapsedRealtime();
            try {IdentityArchiveV2Schema.create(db);}
            finally {
                final long duration=android.os.SystemClock.elapsedRealtime()-started;
                if(duration>=250)io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->
                        "phase=identity_schema_create duration_ms="+duration,null);
            }
        }
        @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion){
            long started=android.os.SystemClock.elapsedRealtime();
            try {
                try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='view'",null)){
                    List<String> views=new ArrayList<>();while(c.moveToNext())views.add(c.getString(0));
                    for(String view:views)db.execSQL("DROP VIEW IF EXISTS \""+view.replace("\"","\"\"")+"\"");
                }
                String[] old={"parameter_blocks","identity_aliases","identity_real_names","identity_session_events",
                        "private_account_pins","private_history_pins","private_session_links","unassigned_observations",
                        "recognition_keys","identity_links","observed_nodes","technical_masks","archived_account_anchors",
                        "account_anchors","accounts","masks","identities","identity_metadata","atoms",
                        "ie2_identity_values","ie2_recognition_keys","ie2_merge_journal","ie2_pending_pvt_cleanup",
                        "ie2_session_owners","ie2_legacy_owner_map","ie2_identities","ie2_networks","ie2_atoms","ie2_metadata"};
                for(String table:old)db.execSQL("DROP TABLE IF EXISTS "+table);
                IdentityArchiveV2Schema.create(db);
            } finally {
                final long duration=android.os.SystemClock.elapsedRealtime()-started;
                if(duration>=250)io.mrarm.irc.util.DiagnosticLog.w("STARTUP",()->
                        "phase=identity_schema_upgrade duration_ms="+duration+
                                " old_version="+oldVersion+" new_version="+newVersion,null);
            }
        }
        @Override public void onDowngrade(SQLiteDatabase db,int oldVersion,int newVersion){throw new IllegalStateException("Unsupported IEv2 downgrade");}
    }
}
