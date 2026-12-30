package io.mrarm.irc.identity;
import static io.mrarm.irc.identity.IdentityRecognition.clean;
import static io.mrarm.irc.identity.IdentityRecognition.unpack;
import static io.mrarm.irc.identity.IdentityRecognition.pack;
import static io.mrarm.irc.identity.IdentityRecognition.keys;
import static io.mrarm.irc.identity.IdentityRecognition.authenticated;
import static io.mrarm.irc.identity.IdentityRecognition.fold;
import io.mrarm.irc.identity.IdentityRecognition.Key;
import io.mrarm.irc.identity.IdentityRecognition.Kind;
import io.mrarm.irc.identity.IdentityRecognition.Sample;
import io.mrarm.irc.identity.IdentityRecognition.Event;
import java.util.Arrays;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy;
import java.util.concurrent.atomic.AtomicLong;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.Set;
import io.mrarm.chatlib.irc.IRCCaseMapping;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Local archive, not recognizer: caller assigns nodes, no IRC/text/account guesses. Serialized worker-only disk access; node IDs are archive-local. */
public final class IdentityArchive {
    public static final int SCHEMA_VERSION = 24;
    public static final int CACHE_IDENTITIES = 4096;
    static final int CACHE_BYTES = 2 * 1024 * 1024; // conservative estimated payload budget
    static final int BATCH_LIMIT = 512;
    private static final long DAY_MS = 86_400_000L;
    private static final String FILE_NAME = "irc-identities.db";
    private static IdentityArchive instance;
    private static final java.util.concurrent.atomic.AtomicLong perfDeadline=new java.util.concurrent.atomic.AtomicLong(),
            perfCpu=new java.util.concurrent.atomic.AtomicLong(),perfCalls=new java.util.concurrent.atomic.AtomicLong();
    private static final ThreadLocal<Boolean> perfInside=new ThreadLocal<>();
    public static void startPerformanceWindow(){perfDeadline.set(android.os.SystemClock.elapsedRealtime()+70_000L);}
    static long beginCpu(){
        long until=perfDeadline.get();
        if(until==0)return -1;
        if(android.os.SystemClock.elapsedRealtime()>until){perfDeadline.compareAndSet(until,0);return -1;}
        if(perfInside.get()!=null)return -1;
        long start=android.os.Debug.threadCpuTimeNanos();
        if(start>=0)perfInside.set(Boolean.TRUE);
        return start;
    }
    static void endCpu(long start){
        if(start<0)return;
        long elapsed=android.os.Debug.threadCpuTimeNanos()-start;
        perfInside.remove();
        if(elapsed>=0){perfCpu.addAndGet(elapsed);perfCalls.incrementAndGet();}
    }
    /** Cache estimates, not process RSS or SQLite native heap attribution. */
    public static long[] performanceStats(Context context){
        IdentityArchive archive;
        synchronized(IdentityArchive.class){archive=instance;}
        long[] result={perfCpu.get(),perfCalls.get(),0,0,0,0,0,0,0,0};
        if(archive!=null&&archive.context==context.getApplicationContext())synchronized(archive){
            result[2]=archive.cacheBytes;result[3]=archive.cache.size();result[4]=archive.committedAtoms.size();
            result[5]=archive.componentCache.members.size();result[6]=archive.liveScopes.size();
            result[7]=archive.componentHits;result[8]=archive.componentMisses;result[9]=archive.committedMasks.size();
        }
        return result;
    }

    private final Context context;
    private final File file;
    private final Store store;
    private final LinkedHashMap<Long, Snapshot> cache = new LinkedHashMap<>(16, .75f, true);
    private int cacheBytes;
    // Only committed dictionary IDs; transaction-local inserts are published after COMMIT.
    private final Map<String,Long> committedAtoms=new LinkedHashMap<String,Long>(64,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Long> eldest){return size()>4096;}
    };
    // Positive technical mask references only; never cache recognition decisions.
    private final Map<List<String>,MaskRef> committedMasks=new LinkedHashMap<List<String>,MaskRef>(64,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<List<String>,MaskRef> e){return size()>4096;}
    };
    // Membership-only cache; UI reads full evidence. Budget limits cache, not recognition.
    private static final int COMPONENT_CACHE_NODES=4096;
    private final ComponentCache componentCache=new ComponentCache(COMPONENT_CACHE_NODES);
    private long componentGeneration=-1,componentRevision=-1,componentLatestAt,componentHits,componentMisses;
    private int componentDays;
    static final class ComponentEntry {
        final List<Long> ids;
        final long from,until;
        ComponentEntry(List<Long> ids,long from,long until){this.ids=ids;this.from=from;this.until=until;}
    }

    /** Evict complete components by node-reference budget; misses never limit recognition. */
    static final class ComponentCache {
        private final int budget;
        private final Map<Long,ComponentEntry> members=new HashMap<>();
        private final LinkedHashSet<ComponentEntry> lru=new LinkedHashSet<>();
        ComponentCache(int budget){this.budget=budget;}
        void clear(){members.clear();lru.clear();}
        private void remove(ComponentEntry entry) {
            lru.remove(entry);
            for(Long id:entry.ids)if(members.get(id)==entry)members.remove(id);
        }
        ComponentEntry get(long id,long now) {
            ComponentEntry entry=members.get(id);
            if(entry==null)return null;
            if(now<entry.from||now>entry.until){remove(entry);return null;}
            lru.remove(entry);lru.add(entry);
            return entry;
        }
        void put(ComponentEntry fresh) {
            if(fresh.ids.size()>budget)return;
            // Overlapping older queries must evict entire indexed components.
            for(Long id:fresh.ids) {
                ComponentEntry old=members.get(id);
                if(old!=null)remove(old);
            }
            while(members.size()+fresh.ids.size()>budget&&!lru.isEmpty())
                remove(lru.iterator().next());
            for(Long id:fresh.ids)members.put(id,fresh);
            lru.add(fresh);
        }
    }

    private void clearComponents(){componentCache.clear();componentLatestAt=0;}
    private long componentCutoff() {
        return Math.max(System.currentTimeMillis(),componentLatestAt)
                -IdentityArchiveSettings.retentionDays(context)*DAY_MS;
    }
    private static final long AMBIGUOUS=-1;
    private long liveGeneration=-1;
    // Session owns token strongly; weak hint dies only after session and queued events. Never evict active sessions.
    private final Map<String,Long> liveScopes=new java.util.WeakHashMap<>();
    private void checkLiveGeneration() {
        long g=generation();
        if(liveGeneration!=g) {liveScopes.clear();committedAtoms.clear();committedMasks.clear();liveGeneration=g;}
    }
    private long lastPrune;
    // The quota may run only after this process has inventoried all PVT owners.
    private boolean quotaPinInventoryReady;
    private static final AtomicLong generation = new AtomicLong();
    public static long generation() { return generation.get(); }
    public static void invalidatePending() { generation.incrementAndGet(); }
    private static final AtomicLong moderationRevision = new AtomicLong();
    public static long moderationRevision() { return moderationRevision.get(); }
    static void invalidateModerationEvidence() { moderationRevision.incrementAndGet(); }
    private String archiveInstance;

    /** External node references use a durable namespace; never reuse it after reset. */
    public synchronized String archiveInstance() {
        if (!file.exists()) return null;
        if (archiveInstance == null) {
            try (Cursor c = store.getReadableDatabase().rawQuery(
                    "SELECT instance FROM identity_metadata WHERE id=1", null)) {
                if (!c.moveToFirst()) throw new IllegalStateException("Missing archive namespace");
                archiveInstance = c.getString(0);
            }
        }
        return archiveInstance;
    }

    public static synchronized IdentityArchive get(Context context) {
        Context appContext = context.getApplicationContext();
        // Singleton follows application context, including preferences and open database.
        if (instance != null && instance.context != appContext) {
            instance.close();
            instance = null;
        }
        if (instance == null) instance = new IdentityArchive(appContext);
        return instance;
    }

    public static boolean exists(Context context) {
        return new File(context.getApplicationContext().getNoBackupFilesDir(), FILE_NAME).exists();
    }

    // Package-private to test reopening the store without resetting application state.
    IdentityArchive(Context context) {
        this.context = context.getApplicationContext();
        file = new File(this.context.getNoBackupFilesDir(), FILE_NAME);
        store = new Store(this.context, file.getAbsolutePath());
    }

    public static final class Mask {
        public final String nick, ident, host, account;
        public final long firstSeen, lastSeen;
        Mask(Cursor c) {
            nick = c.getString(0); ident = c.getString(1); host = c.getString(2);
            account = c.getString(3); firstSeen = c.getLong(4); lastSeen = c.getLong(5);
        }
        int estimatedBytes() {
            return 192 + 2 * (nick.length() + ident.length() + host.length() + account.length());
        }
    }

    public static final class Snapshot {
        public final long id, firstSeen, lastSeen;
        public final String network;
        /** One current mask per technical node. Historical aliases remain in identity_aliases. */
        public final List<Mask> masks;
        public final boolean complete = true;
        Snapshot(long id, Cursor c) {
            this.id=id;network=c.getString(6);firstSeen=c.getLong(4);lastSeen=c.getLong(7);
            masks=c.isNull(8)?Collections.emptyList():Collections.singletonList(new Mask(c));
        }
        int estimatedBytes() {
            int size = 256 + 2 * network.length();
            for (Mask mask : masks) size += mask.estimatedBytes();
            return size;
        }
    }

    private static String value(String v, int max, boolean required) {
        if (v == null) v = "";
        if ((required && v.isEmpty()) || v.length() > max)
            throw new IllegalArgumentException("Invalid identity field");
        for (int i = 0; i < v.length(); i++) {
            if (Character.isWhitespace(v.charAt(i)) || Character.isISOControl(v.charAt(i)))
                throw new IllegalArgumentException("Invalid identity field");
        }
        return v;
    }

    /** Tuple nodes are not people; reversible keys/transitions, never merge IDs. Batch including NICK is atomic. */
    public synchronized boolean recordRecognitionBatch(List<Event> events, long expectedGeneration) {
        if (!IdentityArchiveSettings.isEnabled(context)) return false;
        return recordRecognition(events,expectedGeneration);
    }

    /** PVT/AutoMod may observe with passive collection off; immutable live sample only, never replay. */
    public synchronized boolean recordLiveRecognition(Event event,long expectedGeneration) {
        return recordRecognition(java.util.Collections.singletonList(event),expectedGeneration);
    }

    private boolean recordRecognition(List<Event> events,long expectedGeneration) {
        long cpu=beginCpu();
        try{
        if (expectedGeneration != generation()) return false;
        if (events.size() > BATCH_LIMIT) throw new IllegalArgumentException("Batch too large");
        if (events.isEmpty()) return true;
        checkLiveGeneration();
        SQLiteDatabase db = store.getWritableDatabase();
        Map<String, Long> atoms = new HashMap<String,Long>() {
            @Override public Long get(Object key) {
                Long value=super.get(key);
                return value!=null?value:committedAtoms.get(key);
            }
        };
        Set<Long> changed = new HashSet<>();
        Map<List<String>,MaskRef> masks=new HashMap<>();
        db.beginTransaction();
        try {
            for (Event event : events) {
                if (event.before == null) continue;
                if (!event.before.valid()) {
                    Sample s = event.before;
                    if (s.accountObservation())
                        rememberAccount(db,s.network,mappingCode(s.mapping),
                                atom(db,atoms,fold(s.account,s.mapping)),s.at,s.at);
                    continue;
                }
                long from = recordSample(db, atoms,masks, event.before,0);
                if(from>0)changed.add(from);
                if (event.after != null && event.after.valid()) {
                    long hint=event.transition==Kind.NICK_CHANGE
                            ||event.transition==Kind.ACCOUNT_CHANGE?from:0;
                    long to = recordSample(db, atoms,masks, event.after,hint);
                    if(to>0)changed.add(to);
                    if(from<=0||to<=0)continue;
                    if (from != to) {
                        Object[] args = {Math.min(from,to),Math.max(from,to),event.transition.name(),
                                event.before.at,event.before.at};
                        String sql="UPDATE identity_links SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                                + " WHERE left_id=? AND right_id=? AND kind=?";
                        if(updateRows(db,sql+" AND last_seen>=?",event.before.at,event.before.at,
                                args[0],args[1],args[2],componentCutoff())==0) {
                            // New or previously expired edge may join components.
                            clearComponents();
                            if(updateRows(db,sql,event.before.at,event.before.at,args[0],args[1],args[2])==0)
                                db.execSQL("INSERT INTO identity_links(left_id,right_id,kind,first_seen,last_seen)"
                                        + " VALUES(?,?,?,?,?)",args);
                        }
                    }
                }
            }
            db.setTransactionSuccessful();
        } catch(RuntimeException e) {
            liveScopes.clear();
            committedAtoms.clear();committedMasks.clear();
            clearComponents();
            throw e;
        } finally { db.endTransaction(); }
        committedAtoms.putAll(atoms);committedMasks.putAll(masks);
        for (Long id : changed) invalidate(id);
        // Retention is owned by the history maintenance worker, never by a live observation.
        return true;
        }finally{endCpu(cpu);}
    }

    private long recordSample(SQLiteDatabase db,Map<String,Long> atoms,Map<List<String>,MaskRef> masks,Sample s,long hint) {
        long cutoff=s.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        List<String> key=maskKey(s);
        MaskRef mask=masks.get(key);
        if(mask==null)mask=committedMasks.get(key);
        if(mask==null){mask=maskRef(db,atoms,s);masks.put(key,mask);}
        String accountKey=accountKey(s);
        // Expired recognition evidence remains available for archive browsing;
        // resolveNode applies the separate technical cutoff before assigning ownership.
        long id=resolveNode(db,s,mask,cutoff,hint,false);
        if(id==AMBIGUOUS){
            // Preserve evidence without granting ownership to any candidate.
            if(updateRows(db,"UPDATE unassigned_observations SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    +" WHERE mask_id=? AND nick=? AND account=?",s.at,s.at,mask.id,s.nick,s.account)==0)
                db.execSQL("INSERT INTO unassigned_observations VALUES(?,?,?,?,?)",
                        new Object[]{mask.id,s.nick,s.account,s.at,s.at});
            return 0;
        }
        long n=atom(db,atoms,s.nick),i=atom(db,atoms,s.ident),h=atom(db,atoms,s.host);
        long rawAccount=atom(db,atoms,s.account),foldedAccount=atom(db,atoms,accountKey);
        long unknown=atom(db,atoms,"");
        boolean created=id==0;
        if(created) {
            ContentValues row=new ContentValues();
            row.put("network",s.network);row.put("first_seen",s.at);row.put("last_seen",s.at);
            id=db.insertOrThrow("identities",null,row);
            db.execSQL("INSERT INTO observed_nodes(identity_id,mapping,nick,ident,host,account,account_key,last_seen)"
                    + " VALUES(?,?,?,?,?,?,?,?)",new Object[]{id,mappingCode(s.mapping),n,i,h,rawAccount,foldedAccount,s.at});
        } else {
            // Missing tags/logout neither erase last account nor refresh authenticated evidence.
            if(!accountKey.isEmpty()) {
                db.execSQL("UPDATE observed_nodes SET account=?,account_key=? WHERE identity_id=? AND account_key=?",
                        new Object[]{rawAccount,foldedAccount,id,unknown});
                db.execSQL("UPDATE identity_aliases SET account_key=? WHERE identity_id=? AND account_key=?",
                        new Object[]{foldedAccount,id,unknown});
            }
            db.execSQL("UPDATE observed_nodes SET nick=?,ident=?,host=?,"
                    + "account=CASE WHEN account_key=? OR ?<>? THEN ? ELSE account END,last_seen=?"
                    + " WHERE identity_id=? AND last_seen<=?",
                    new Object[]{n,i,h,unknown,foldedAccount,unknown,rawAccount,s.at,id,s.at});
        }
        long ownerAccount=foldedAccount;
        if(!created)try(Cursor row=db.rawQuery("SELECT account_key FROM observed_nodes WHERE identity_id=?",new String[]{str(id)})) {
            if(!row.moveToFirst())throw new IllegalStateException("Missing technical identity");
            ownerAccount=row.getLong(0);
        }
        // New nodes have no aliases or dates to update yet.
        if(created||updateRows(db,"UPDATE identity_aliases SET nick=CASE WHEN last_seen<=? THEN ? ELSE nick END,"
                + "first_seen=min(first_seen,?),last_seen=max(last_seen,?) WHERE identity_id=? AND mask_id=? AND nick_key=? AND account_key=?",
                s.at,n,s.at,s.at,id,mask.id,mask.nick,ownerAccount)==0)
            db.execSQL("INSERT INTO identity_aliases(identity_id,nick,mask_id,nick_key,account_key,first_seen,last_seen)"
                    + " VALUES(?,?,?,?,?,?,?)",new Object[]{id,n,mask.id,mask.nick,ownerAccount,s.at,s.at});
        if(!created)db.execSQL("UPDATE identities SET first_seen=min(first_seen,?),last_seen=max(last_seen,?) WHERE id=?",
                new Object[]{s.at,s.at,id});
        if(!accountKey.isEmpty())rememberAccount(db,s.network,mappingCode(s.mapping),foldedAccount,s.at,s.at);
        recordRealName(db,atoms,id,s.realname,s.at);
        recordKeys(db,atoms,s,id,created);
        if(!s.sessionScope.isEmpty())liveScopes.put(s.sessionScope,id);
        return id;
    }

    /** GECOS is descriptive evidence attached to one observed node, never a recognition key. */
    private static void recordRealName(SQLiteDatabase db,Map<String,Long> atoms,long identity,
                                       String realname,long at) {
        if(!IdentityRecognition.validRealname(realname))return;
        long name=atom(db,atoms,realname);
        if(updateRows(db,"UPDATE identity_real_names SET first_seen=min(first_seen,?),"
                +"last_seen=max(last_seen,?) WHERE identity_id=? AND real_name=?",at,at,identity,name)==0)
            db.execSQL("INSERT INTO identity_real_names(identity_id,real_name,first_seen,last_seen) VALUES(?,?,?,?)",
                    new Object[]{identity,name,at,at});
    }

    /** Preserve blocks; invalidate membership only on inserted/revived keys. */
    private void recordKeys(SQLiteDatabase db,Map<String,Long> atoms,Sample sample,
                            long id,boolean created) {
        List<Key> keys=keys(sample);
        if(keys.isEmpty())return;
        List<Object> args=new ArrayList<>(4+keys.size()*4);
        Collections.addAll(args,sample.at,sample.at,id);
        for(Key key:keys)
            for(long ref:keyRefs(db,atoms,key))args.add(ref);
        String tuples=String.join(",",Collections.nCopies(keys.size(),"(?,?,?,?)"));
        if(!created) {
            String sql="UPDATE recognition_keys SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    +" WHERE identity_id=? AND (kind,p1,p2,p3) IN (VALUES "+tuples+") AND last_seen";
            args.add(componentCutoff());
            if(updateRows(db,sql+">=?",args.toArray())==keys.size())return;
            updateRows(db,sql+"<?",args.toArray());
            args.remove(args.size()-1);
        }
        clearComponents();
        // Reuse the tuple arguments; OR IGNORE keeps existing dates and blocks.
        db.execSQL("INSERT OR IGNORE INTO recognition_keys(identity_id,kind,p1,p2,p3,first_seen,last_seen)"
                +" SELECT ?3,column1,column2,column3,column4,?1,?2 FROM (VALUES "+tuples+")",args.toArray());
        refreshBlocks(db,id,true);
    }

    private static void refreshBlocks(SQLiteDatabase db,long id,boolean onlyIfExcluded){
        db.execSQL("UPDATE recognition_keys SET blocked=(blocked&1)|2*((kind,p1,p2,p3) IN"
                +"(SELECT p.kind,p.p1,p.p2,p.p3 FROM key_parameters p JOIN parameter_blocks b"
                +" USING(identity_id,field,atom) WHERE p.identity_id=?)) WHERE identity_id=?"
                +(onlyIfExcluded?" AND identity_id IN(SELECT identity_id FROM parameter_blocks)":""),
                new Object[]{id,id});
    }

    public static final class Parameter {
        public final int field;
        public final long atom;
        public final String value;
        public final boolean blocked;
        Parameter(Cursor c){field=c.getInt(0);atom=c.getLong(1);value=field>=5?describeSuffix(c.getString(2),field-3):c.getString(2);blocked=c.getInt(3)!=0;}
    }

    public synchronized List<Parameter> parameters(long node,long now,int offset,int limit){
        checkLimit(limit);
        List<Parameter> result=new ArrayList<>();
        if(!file.exists())return result;
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT p.field,p.atom,a.value,EXISTS(SELECT 1 FROM parameter_blocks b"
                +" WHERE b.identity_id=? AND b.field=p.field AND b.atom=p.atom)"
                +" FROM (SELECT field,atom FROM key_parameters WHERE identity_id=? AND (last_seen>=? OR "+pinned("key_parameters.identity_id")+")"
                +" UNION SELECT field,atom FROM parameter_blocks WHERE identity_id=?) p JOIN atoms a ON a.id=p.atom"
                +" ORDER BY p.field,a.value LIMIT ? OFFSET ?",new String[]{str(node),str(node),
                        str(IdentityArchiveSettings.archiveCutoff(context,now)),str(node),str(limit),str(offset)})){
            while(c.moveToNext())result.add(new Parameter(c));
        }
        return result;
    }

    public synchronized boolean setParameters(long node,long g,List<Parameter> page,boolean[] checked){
        if(g!=generation()||!file.exists()||page.size()!=checked.length)return false;
        SQLiteDatabase db=store.getWritableDatabase();
        db.beginTransaction();
        try{
            for(int i=0;i<checked.length;i++){
                Parameter p=page.get(i);
                if(p.blocked==checked[i])continue;
                int changed=checked[i]?updateRows(db,"INSERT OR IGNORE INTO parameter_blocks"
                        +" SELECT ?,?,? WHERE EXISTS(SELECT 1 FROM key_parameters WHERE identity_id=? AND field=? AND atom=?)",
                        node,p.field,p.atom,node,p.field,p.atom):db.delete("parameter_blocks",
                        "identity_id=? AND field=? AND atom=?",new String[]{str(node),str(p.field),str(p.atom)});
                if(changed!=1)return false;
            }
            refreshBlocks(db,node,false);db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        invalidateModerationEvidence();return true;
    }

    public static final class Evidence {
        public final long from, to, lastSeen;
        public final String kind, key;
        Evidence(long from, long to, String kind, String key, long lastSeen) {
            this.from=from;this.to=to;this.kind=kind;this.key=key;this.lastSeen=lastSeen;
        }
    }

    /** Account anchor is server-observed, not a person/node; survives masks while observed or pinned. */
    public static final class AccountAnchor {
        public final long id, firstSeen, lastSeen;
        public final String network, account;
        public final IRCCaseMapping mapping;
        AccountAnchor(Cursor c) {
            id=c.getLong(0);network=c.getString(1);
            int code=c.getInt(2);
            mapping=mappingFromCode(code);
            account=c.getString(3);firstSeen=c.getLong(4);lastSeen=c.getLong(5);
        }
    }

    public static final class Candidates {
        public final List<Long> ids;
        public final List<Evidence> evidence;
        public final boolean complete;
        /** Account anchors never bypass suppressed edges; related() uses only live graph. */
        public final AccountAnchor accountAnchor;
        Candidates(Set<Long> ids, List<Evidence> evidence, boolean complete) {
            this(ids,evidence,complete,null);
        }
        Candidates(Set<Long> ids, List<Evidence> evidence, boolean complete, AccountAnchor accountAnchor) {
            this.ids=Collections.unmodifiableList(new ArrayList<>(ids));
            this.evidence=Collections.unmodifiableList(evidence);
            this.complete=complete;
            this.accountAnchor=accountAnchor;
        }
        public boolean ambiguous() { return !complete || ids.size()>1; }
    }

    static long canonicalColorId(List<Long> ids) {
        return ids==null||ids.isEmpty()?0:Collections.min(ids);
    }

    private long appearanceColorId(long node) {
        return canonicalColorId(moderationProjectionIds(node,System.currentTimeMillis(),64));
    }

    /** Worker-only: reuse the live scope. */
    synchronized long liveColorId(Sample s,long g) {
        long cpu=beginCpu();
        try{
        if(g!=generation()||!s.valid()||s.sessionScope.isEmpty())return 0;
        checkLiveGeneration();
        Long known=liveScopes.get(s.sessionScope);
        long node=known==null?ensureModerationObservation(s,g):known;
        return node<=0?0:appearanceColorId(node);
        }finally{endCpu(cpu);}
    }

    /** Exact raw observation anchor, not a recognized identity. Worker-only. */
    public synchronized long findObservationNode(Sample sample) {
        long cpu=beginCpu();
        try{
        if(!sample.valid()||!file.exists())return 0;
        long cutoff=sample.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        SQLiteDatabase db=store.getReadableDatabase();
        checkLiveGeneration();
        long id=resolveNode(db,sample,readMask(db,sample),cutoff,0,true);
        return id>0?id:0;
        }finally{endCpu(cpu);}
    }

    /** Live moderation refreshes exact alias/account even if passive off; coalesce repeated writes, never distinct identities. */
    public synchronized long ensureModerationObservation(Sample sample,long expectedGeneration) {
        long cpu=beginCpu();
        try{
        if(expectedGeneration!=generation()||!sample.valid())return 0;
        long node=0;
        boolean refresh=true;
        if(file.exists()) {
            SQLiteDatabase db=store.getReadableDatabase();
            checkLiveGeneration();
            MaskRef mask=readMask(db,sample);
            node=resolveNode(db,sample,mask,sample.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS,0,true);
            if(node<0)node=0;
            if(node>0)refresh=!observationFresh(db,node,mask,sample);
        }
        if(refresh) {
            if(!recordLiveRecognition(new Event(sample),expectedGeneration))return 0;
            node=findObservationNode(sample);
        }
        if(node>0&&!sample.sessionScope.isEmpty())liveScopes.put(sample.sessionScope,node);
        return node;
        }finally{endCpu(cpu);}
    }

    /** One alias/account freshness query; no hot-path key generation or repeated mask/dictionary reads. */
    private static boolean observationFresh(SQLiteDatabase db,long node,MaskRef mask,Sample sample) {
        String account=accountKey(sample);
        String sql="SELECT last_seen"+(account.isEmpty()?"":",(SELECT last_seen FROM recognition_keys"
                +" WHERE identity_id=? AND kind=1 AND p1=(SELECT id FROM atoms WHERE value=?)"
                +" AND p2=(SELECT id FROM atoms WHERE value=?) AND p3=(SELECT id FROM atoms WHERE value=''))")
                +" FROM identity_aliases WHERE identity_id=? AND mask_id=? AND nick_key=?";
        String[] args=account.isEmpty()?new String[]{str(node),str(mask.id),str(mask.nick)}:
                new String[]{str(node),sample.mapping.name(),account,str(node),str(mask.id),str(mask.nick)};
        long min=sample.at-60_000L;
        try(Cursor c=db.rawQuery(sql,args)) {
            return c.moveToFirst()&&c.getLong(0)>=min&&
                    (account.isEmpty()||(!c.isNull(1)&&c.getLong(1)>=min));
        }
    }

    /** Direct candidates only; never choose one silently. Lookup is worker-only. */
    public synchronized Candidates findCandidates(Sample sample, int limit) {
        checkLimit(limit);
        Set<Long> ids=new LinkedHashSet<>();
        List<Evidence> edges=new ArrayList<>();
        if(!sample.valid() || !file.exists()) return new Candidates(ids,edges,true);
        SQLiteDatabase db=store.getReadableDatabase();
        long cutoff=sample.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        boolean complete=true;
        for(Key k:keys(sample)) {
            long[] refs=keyRefs(db,null,k);
            if(refs[1]==0||refs[2]==0||refs[3]==0)continue;
            try(Cursor c=db.rawQuery("SELECT k.identity_id,k.last_seen FROM recognition_keys k"
                    + " JOIN identities t ON t.id=k.identity_id"
                    + " WHERE t.network=? AND k.kind=? AND k.p1=? AND k.p2=? AND k.p3=? AND k.blocked=0"
                    + " AND "+activeKey("k")+" ORDER BY k.identity_id LIMIT ?",
                    new String[]{sample.network,str(refs[0]),str(refs[1]),str(refs[2]),str(refs[3]),
                            str(cutoff),str(limit+1)})) {
                int n=0;
                while(c.moveToNext()) {
                    if(++n>limit || (ids.size()>=limit&&!ids.contains(c.getLong(0)))) {complete=false;break;}
                    ids.add(c.getLong(0));edges.add(new Evidence(0,c.getLong(0),k.kind.name(),k.value(),c.getLong(1)));
                }
            }
        }
        return new Candidates(ids,edges,complete,lookupAccountAnchor(db,sample.network,sample.mapping,sample.account));
    }

    /** Recompute reversible graph: expiry/block may split it. One evidence star per key, no destructive merges; incomplete results are never definitive. */
    public synchronized Candidates related(long id,long now,int limit) {
        checkLimit(limit);
        return relatedInternal(id,now,limit,Math.min(4096,limit*16));
    }

    /** Complete graph for consumers that need every result; UI paginates presentation. */
    public synchronized Candidates relatedComplete(long id,long now) {
        return relatedInternal(id,now,-1,-1);
    }

    /** Moderation cache: complete verified membership shared by all nodes; forward clock and all edges still valid. Old pins may prevent caching, never recognition. */
    public synchronized List<Long> moderationComponentIds(long id,long now) {
        return moderationIds(id,now,-1);
    }

    /** Null means incomplete bounded projection. Host expands cold large components on demand; cached full membership serves bounded readers. */
    public synchronized List<Long> moderationProjectionIds(long id,long now,int limit) {
        checkLimit(limit);
        return moderationIds(id,now,limit);
    }

    private List<Long> moderationIds(long id,long now,int limit) {
        long cpu=beginCpu();
        try{
        int days=IdentityArchiveSettings.retentionDays(context);
        long g=generation(),r=moderationRevision();
        if(g!=componentGeneration||r!=componentRevision||days!=componentDays) {
            clearComponents();componentGeneration=g;componentRevision=r;componentDays=days;
        }
        if(!file.exists()){clearComponents();return Collections.emptyList();}
        ComponentEntry entry=componentCache.get(id,now);
        if(entry!=null){componentHits++;return entry.ids;}
        componentMisses++;
        GraphWalk result=walkComponent(id,now,limit,limit<0?-1:Math.min(4096,limit*16),false);
        if(!result.seen.contains(id)||g!=generation()||r!=moderationRevision()
                ||days!=IdentityArchiveSettings.retentionDays(context))
            return Collections.emptyList();
        if(!result.complete)return limit<0?Collections.emptyList():null;
        long lifetime=days*DAY_MS;
        long until=result.oldestEdge>Long.MAX_VALUE-lifetime?Long.MAX_VALUE:result.oldestEdge+lifetime;
        List<Long> ids=Collections.unmodifiableList(new ArrayList<>(result.seen));
        if(until>=now&&ids.size()<=COMPONENT_CACHE_NODES) {
            componentCache.put(new ComponentEntry(ids,now,until));
            componentLatestAt=Math.max(componentLatestAt,now);
        }
        return ids;
        }finally{endCpu(cpu);}
    }

    /** Shared walk: moderation needs complete membership/expiry; UI also needs evidence. */
    private static final class GraphWalk {
        final Set<Long> seen=new LinkedHashSet<>();
        final List<Evidence> edges;
        final boolean withEvidence;
        boolean complete=true;
        long oldestEdge=Long.MAX_VALUE;
        long edgeCount;
        GraphWalk(boolean withEvidence) {
            this.withEvidence=withEvidence;
            edges=withEvidence?new ArrayList<>():Collections.emptyList();
        }
        boolean accept(long from,long to,String kind,String key,long at,int limit,int edgeLimit) {
            if((edgeLimit>=0&&edgeCount>=edgeLimit)||(limit>=0&&seen.size()>=limit&&!seen.contains(to))) {
                complete=false;return false;
            }
            edgeCount++;
            oldestEdge=Math.min(oldestEdge,at);
            if(withEvidence)edges.add(new Evidence(from,to,kind,key,at));
            return true;
        }
    }

    private Candidates relatedInternal(long id,long now,int limit,int edgeLimit) {
        GraphWalk result=walkComponent(id,now,limit,edgeLimit,true);
        return new Candidates(result.seen,result.edges,result.complete);
    }

    /** Shared OR traversal for every identity consumer. */
    private GraphWalk walkComponent(long id,long now,int limit,int edgeLimit,boolean withEvidence) {
        GraphWalk result=new GraphWalk(withEvidence);
        if(!file.exists())return result;
        SQLiteDatabase db=store.getReadableDatabase();
        String network;
        try(Cursor c=db.rawQuery("SELECT network FROM identities WHERE id=?",new String[]{str(id)})) {
            if(!c.moveToFirst())return result;
            network=c.getString(0);
        }
        String cutoff=str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS);
        java.util.ArrayDeque<Long> queue=new java.util.ArrayDeque<>();
        result.seen.add(id);queue.add(id);
        Set<String> expandedKeys=new HashSet<>(),expandedLinks=new HashSet<>();
        String keySql="SELECT k.identity_id,k.kind,k.p1,k.p2,k.p3,k.last_seen"
                +(withEvidence?",a.value,b.value,d.value FROM recognition_keys k JOIN atoms a ON a.id=k.p1"
                        +" JOIN atoms b ON b.id=k.p2 JOIN atoms d ON d.id=k.p3":" FROM recognition_keys k");
        String keyFilter=" AND k.blocked=0"
                +" AND "+activeKey("k")+" ORDER BY k.identity_id,k.kind,k.p1,k.p2,k.p3";
        String membersSql="SELECT k.identity_id,k.last_seen FROM recognition_keys k JOIN identities t ON t.id=k.identity_id"
                +" WHERE k.kind=? AND k.p1=? AND k.p2=? AND k.p3=? AND k.identity_id<>?"
                +" AND t.network=? AND k.blocked=0 AND "+activeKey("k")
                +" ORDER BY k.identity_id LIMIT ?";
        String linksSql=" SELECT f.id,identity_links.left_id,identity_links.right_id,identity_links.kind,identity_links.last_seen"
                +" FROM frontier f JOIN identity_links"
                +" ON (identity_links.left_id=f.id OR identity_links.right_id=f.id)"
                +" WHERE identity_links.blocked=0 AND (identity_links.last_seen>=? OR "+retainedLink()+")"
                +" ORDER BY f.id,identity_links.left_id,identity_links.right_id,identity_links.kind";
        // Batch full frontiers; UI and bounded projections preserve BFS order.
        int batchSize=!withEvidence&&limit<0?128:1;
        String rowLimit=str(edgeLimit<0?-1:edgeLimit+1);
        while(!queue.isEmpty()&&result.complete) {
            int count=Math.min(batchSize,queue.size());
            List<String> args=new ArrayList<>(count+2);
            for(int i=0;i<count;i++)args.add(str(queue.remove()));
            args.add(cutoff);
            String placeholders=String.join(",",Collections.nCopies(count,"?"));
            try(Cursor keys=db.rawQuery(keySql+" WHERE k.identity_id IN ("+placeholders+")"+keyFilter,
                    args.toArray(new String[0]))) {
                while(result.complete&&keys.moveToNext()) {
                    long from=keys.getLong(0);
                    String f=str(from),code=keys.getString(1),p1=keys.getString(2),p2=keys.getString(3),p3=keys.getString(4);
                    if(!expandedKeys.add(code+":"+p1+":"+p2+":"+p3))continue;
                    String kind=null,value=null;
                    if(withEvidence) {
                        Kind criterion=Kind.fromCode(keys.getInt(1));
                        kind=criterion.name();
                        value=criterion.keyArity()==2
                                ?pack(keys.getString(6),keys.getString(7))
                                :pack(keys.getString(6),keys.getString(7),keys.getString(8));
                    }
                    long lastSeen=keys.getLong(5);
                    try(Cursor members=db.rawQuery(membersSql,new String[]{code,p1,p2,p3,f,network,cutoff,rowLimit})) {
                        while(members.moveToNext()) {
                            long to=members.getLong(0);
                            if(!result.accept(from,to,kind,value,Math.min(lastSeen,members.getLong(1)),limit,edgeLimit))break;
                            if(result.seen.add(to))queue.add(to);
                        }
                    }
                }
            }
            if(!result.complete)break;
            String frontier="WITH frontier(id) AS (VALUES "+
                    String.join(",",Collections.nCopies(count,"(CAST(? AS INTEGER))"))+")";
            try(Cursor links=db.rawQuery(frontier+linksSql,args.toArray(new String[0]))) {
                while(links.moveToNext()) {
                    long from=links.getLong(0),left=links.getLong(1),right=links.getLong(2);
                    String kind=links.getString(3);
                    if(!expandedLinks.add(left+":"+right+":"+kind))continue;
                    long to=left==from?right:left;
                    if(!result.accept(from,to,kind,"",links.getLong(4),limit,edgeLimit))break;
                    if(result.seen.add(to))queue.add(to);
                }
            }
        }
        return result;
    }

    private static final String ACCOUNT_MEMBERS=" JOIN recognition_keys k ON k.p2=x.account AND k.kind=1 AND k.blocked=0"
            +" JOIN identities t ON t.id=k.identity_id AND t.network=x.network"
            +" JOIN atoms m ON m.id=k.p1 AND m.value=CASE x.mapping WHEN 1 THEN 'ASCII' WHEN 2 THEN 'RFC1459' ELSE 'STRICT_RFC1459' END"
            +" WHERE "+activeKey("k");

    synchronized AccountAnchor privateAccountAnchor(long node, Sample sample) {
        if(!sample.valid()||!file.exists()||!authenticated(sample.account))return null;
        try(Cursor c=store.getReadableDatabase().rawQuery(ACCOUNT_ANCHOR_SELECT+ACCOUNT_MEMBERS
                +" AND k.identity_id=? AND x.mapping=? AND a.value=?",
                new String[]{str(sample.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS),
                        str(node),str(mappingCode(sample.mapping)),accountKey(sample)})){
            return c.moveToFirst()?new AccountAnchor(c):null;
        }
    }

    synchronized long accountNode(long account,long now) {
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT k.identity_id FROM account_anchors x"+ACCOUNT_MEMBERS
                +" AND x.id=? LIMIT 1",new String[]{str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS),str(account)})){
            return c.moveToFirst()?c.getLong(0):0;
        }
    }

    /** Browsing only: use a historical account match only when it identifies one node. */
    private long archivedAccountNodeForBrowser(long account) {
        String sql="SELECT DISTINCT k.identity_id FROM archived_account_anchors x"
                +" JOIN recognition_keys k ON k.p2=x.account AND k.kind=1 AND k.blocked=0"
                +" JOIN identities t ON t.id=k.identity_id AND t.network=x.network"
                +" JOIN atoms m ON m.id=k.p1 AND m.value=CASE x.mapping WHEN 1 THEN 'ASCII'"
                +" WHEN 2 THEN 'RFC1459' ELSE 'STRICT_RFC1459' END"
                +" WHERE x.id=? AND k.first_seen<=x.last_seen AND k.last_seen>=x.first_seen LIMIT 2";
        try(Cursor c=store.getReadableDatabase().rawQuery(sql,new String[]{str(account)})) {
            if(!c.moveToFirst())return 0;
            long node=c.getLong(0);
            return c.moveToNext()?0:node;
        }
    }

    synchronized void addAccountOwners(Set<String> owners,String instance,List<Long> nodes,long now) {
        for(int i=0;i<nodes.size();i+=128){
            String ids=nodes.subList(i,Math.min(i+128,nodes.size())).toString().replace('[','(').replace(']',')');
            try(Cursor c=store.getReadableDatabase().rawQuery("SELECT DISTINCT x.id FROM account_anchors x"+ACCOUNT_MEMBERS
                    +" AND k.identity_id IN"+ids,new String[]{str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS)})){
                while(c.moveToNext())owners.add(instance+"/account/"+c.getLong(0));
            }
        }
    }

    public enum SearchField { NICK, IDENT, HOST, ACCOUNT, ALL }

    public static final class SearchHit {
        public final long id;
        public final String network;
        public final Mask mask;
        SearchHit(Cursor c) {
            mask=new Mask(c);id=c.getLong(6);network=c.getString(7);
        }
    }

    public static final class SearchPage {
        public final List<SearchHit> observations;
        public final List<AccountAnchor> accounts;
        public final boolean more;
        SearchPage(List<SearchHit> observations,List<AccountAnchor> accounts,boolean more) {
            this.observations=Collections.unmodifiableList(observations);
            this.accounts=Collections.unmodifiableList(accounts);
            this.more=more;
        }
    }

    /** A search result is a connected component, never merely a matching nick. */
    public static final class IdentityGroup {
        public final long node;
        public final String network;
        public final List<Mask> observations;
        public final AccountAnchor account;
        IdentityGroup(long node,String network,List<Mask> observations,AccountAnchor account) {
            this.node=node;this.network=network;
            this.observations=Collections.unmodifiableList(observations);this.account=account;
        }
    }
    public static final class GroupPage {
        public final List<IdentityGroup> groups;
        public final boolean more;
        GroupPage(List<IdentityGroup> groups,boolean more) {
            this.groups=Collections.unmodifiableList(groups);this.more=more;
        }
    }
    /** Group before paginating; a component cannot recur on another page. */
    public synchronized GroupPage searchGrouped(String network,SearchField field,String query,
            long now,int offset,int limit,boolean exact) {
        if(offset<0||limit<1||limit>100)throw new IllegalArgumentException("Invalid group page");
        Set<Long> seenNodes=new HashSet<>(),seenAccounts=new HashSet<>();
        List<IdentityGroup> selected=new ArrayList<>();
        int groupCount=0,rawOffset=0;
        boolean more=false;
        while(true) {
            SearchPage page=searchLocal(network,field,query,now,rawOffset,100,exact,true);
            List<Long> nodes=new ArrayList<>();
            for(SearchHit hit:page.observations)nodes.add(hit.id);
            List<AccountAnchor> accounts=page.accounts;
            for(int i=0;i<nodes.size()+accounts.size();i++) {
                AccountAnchor account=i<nodes.size()?null:accounts.get(i-nodes.size());
                long node=account==null?nodes.get(i):accountNode(account.id,now);
                if(account!=null&&node==0)node=archivedAccountNodeForBrowser(account.id);
                if(account!=null&&!seenAccounts.add(account.id))continue;
                if(node>0) {
                    if(seenNodes.contains(node))continue;
                    List<Long> members=moderationComponentIds(node,now);
                    if(members.isEmpty())throw new IllegalStateException("Incomplete identity component");
                    seenNodes.addAll(members);
                    if(groupCount++<offset)continue;
                    if(selected.size()>=limit){more=true;break;}
                    List<Mask> masks=new ArrayList<>();
                    long cutoff=IdentityArchiveSettings.archiveCutoff(context,now);
                    String groupNetwork=null;
                    for(long member:members) {
                        Snapshot snapshot=readIdentity(member);
                        if(snapshot==null)continue;
                        if(groupNetwork==null)groupNetwork=snapshot.network;
                        boolean keep=retained(member);
                        for(Mask mask:snapshot.masks)
                            if(mask.lastSeen>=cutoff||keep)masks.add(mask);
                        try(Cursor aliases=store.getReadableDatabase().rawQuery(
                                "SELECT n.value,i.value,h.value,'',a.first_seen,a.last_seen"
                                +" FROM identity_aliases a JOIN technical_masks t ON t.id=a.mask_id"
                                +" JOIN atoms n ON n.id=a.nick JOIN atoms i ON i.id=t.ident"
                                +" JOIN atoms h ON h.id=t.host WHERE a.identity_id=?"
                                +" AND (a.last_seen>=? OR "+pinned("a.identity_id")+")",
                                new String[]{str(member),str(cutoff)})) {
                            while(aliases.moveToNext())masks.add(new Mask(aliases));
                        }
                    }
                    masks.sort((a,b)->Long.compare(b.lastSeen,a.lastSeen));
                    if(!masks.isEmpty())selected.add(new IdentityGroup(node,groupNetwork,masks,null));
                    else if(account!=null)selected.add(new IdentityGroup(0,account.network,Collections.emptyList(),account));
                    else groupCount--;
                } else if(account!=null) {
                    if(groupCount++<offset)continue;
                    if(selected.size()>=limit){more=true;break;}
                    selected.add(new IdentityGroup(0,account.network,Collections.emptyList(),account));
                }
            }
            if(more||!page.more)break;
            rawOffset+=100;
        }
        return new GroupPage(selected,more);
    }

    /** Exact matching API retained for callers that require the original semantics. */
    public synchronized SearchPage searchLocal(String network,SearchField field,String query,
                                               long now,int offset,int limit) {
        return searchLocal(network,field,query,now,offset,limit,true,false);
    }

    /** Local discovery only: patterns never modify recognition or the stored data. */
    public synchronized SearchPage searchLocal(String network,SearchField field,String query,
                                               long now,int offset,int limit,boolean exact,boolean wildcards) {
        if(field==null||now<=0||offset<0||limit<1||limit>100)
            throw new IllegalArgumentException("Invalid local identity search");
        query=value(query,(field==SearchField.HOST||field==SearchField.ALL)?192:64,true);
        if(network!=null)network=value(network,256,true);
        List<SearchHit> hits=new ArrayList<>();
        List<AccountAnchor> anchors=new ArrayList<>();
        if(!file.exists())return new SearchPage(hits,anchors,false);
        SQLiteDatabase db=store.getReadableDatabase();
        long cutoff=IdentityArchiveSettings.archiveCutoff(context,now);
        List<String> args=new ArrayList<>();
        args.add(str(cutoff));
        if(network!=null)args.add(network);
        List<String> conditions=new ArrayList<>();
        if(field==SearchField.NICK||field==SearchField.ALL)
            conditions.add(searchCondition("n.value","m.mapping",args,query,true,exact,wildcards));
        if(field==SearchField.IDENT||field==SearchField.ALL)
            conditions.add(searchCondition("i.value","m.mapping",args,query,false,exact,wildcards));
        if(field==SearchField.HOST||field==SearchField.ALL)
            conditions.add(searchCondition("h.value","m.mapping",args,query,false,exact,wildcards));
        if(field==SearchField.ACCOUNT||field==SearchField.ALL)
            conditions.add(searchCondition("a.value","m.mapping",args,query,true,exact,wildcards));
        for (boolean nick:new boolean[]{true,false}) {
            if (!(field==SearchField.ALL || field==(nick?SearchField.NICK:SearchField.ACCOUNT))) continue;
            String table=nick?"identity_aliases":"recognition_keys";
            String key=nick?"nick":"p2";
            args.add(str(cutoff));
            String match=searchCondition("v.value","m.mapping",args,query,true,exact,wildcards);
            conditions.add("EXISTS(SELECT 1 FROM "+table+" x JOIN atoms v ON v.id=x."+key
                    +" WHERE x.identity_id=m.identity_id"+(nick?"":" AND x.kind=1")
                    +" AND (x.last_seen>=? OR "+pinned("x.identity_id")+") AND "+match+")");
        }
        args.add(str(limit+1));args.add(str(offset));
        try(Cursor c=db.rawQuery("SELECT n.value,i.value,h.value,a.value,t.first_seen,m.last_seen,m.identity_id,t.network"
                + " FROM observed_nodes m JOIN identities t ON t.id=m.identity_id"
                + " JOIN atoms n ON n.id=m.nick JOIN atoms i ON i.id=m.ident"
                + " JOIN atoms h ON h.id=m.host JOIN atoms a ON a.id=m.account"
                + " WHERE (m.last_seen>=? OR "+pinned("m.identity_id")+")" +(network==null?"":" AND t.network=?")
                + " AND ("+String.join(" OR ",conditions)+") ORDER BY m.last_seen DESC,m.identity_id LIMIT ? OFFSET ?",
                args.toArray(new String[0]))) {
            while(c.moveToNext())hits.add(new SearchHit(c));
        }
        if((field==SearchField.ACCOUNT||field==SearchField.ALL) && (wildcards||authenticated(query))) {
            args.clear();
            if(network!=null)args.add(network);
            String condition=searchCondition("a.value","x.mapping",args,query,true,exact,wildcards);
            args.add(str(limit+1));args.add(str(offset));
            try(Cursor c=db.rawQuery("SELECT x.id,x.network,x.mapping,a.value,x.first_seen,x.last_seen"
                    + " FROM (SELECT id,network,mapping,account,first_seen,last_seen FROM account_anchors"
                    + " UNION ALL SELECT id,network,mapping,account,first_seen,last_seen FROM archived_account_anchors) x"
                    + " JOIN atoms a ON a.id=x.account WHERE "
                    +(network==null?"":"x.network=? AND ")+condition
                    +" ORDER BY x.last_seen DESC,x.id LIMIT ? OFFSET ?",args.toArray(new String[0]))) {
                while(c.moveToNext())anchors.add(new AccountAnchor(c));
            }
        }
        boolean more=hits.size()>limit||anchors.size()>limit;
        if(hits.size()>limit)hits.remove(hits.size()-1);
        if(anchors.size()>limit)anchors.remove(anchors.size()-1);
        return new SearchPage(hits,anchors,more);
    }

    private static String searchPattern(String query,boolean exact,boolean wildcards) {
        StringBuilder out=new StringBuilder();
        if(!exact)out.append('%');
        for(int i=0;i<query.length();i++) {
            char c=query.charAt(i);
            if(wildcards&&c=='*')out.append('%');
            else if(wildcards&&c=='?')out.append('_');
            else {if(c=='%'||c=='_'||c=='!')out.append('!');out.append(c);}
        }
        if(!exact)out.append('%');
        return out.toString();
    }

    private static String searchCondition(String column,String mapping,List<String> args,String query,
                                          boolean irc,boolean exact,boolean wildcards) {
        String pattern=searchPattern(query,exact,wildcards);
        if(!irc) {
            args.add(pattern);
            return column+" LIKE ? ESCAPE '!' COLLATE NOCASE";
        }
        String ascii="lower("+column+")";
        String strict="replace(replace(replace("+ascii+",'[','{'),']','}'),char(92),'|')";
        String rfc="replace("+strict+",'^','~')";
        args.add(fold(pattern,IRCCaseMapping.RFC1459));
        args.add(fold(pattern,IRCCaseMapping.STRICT_RFC1459));
        args.add(fold(pattern,IRCCaseMapping.ASCII));
        return "(CASE "+mapping+" WHEN 2 THEN "+rfc+" WHEN 3 THEN "+strict
                +" ELSE "+ascii+" END LIKE CASE "+mapping+" WHEN 2 THEN ? WHEN 3 THEN ? ELSE ? END ESCAPE '!')";
    }

    /** Active or suppressed evidence attached to one node. No implicit merges. */
    public static final class Membership {
        public final long node,other,lastSeen;
        public final String kind,key;
        public final boolean blocked,parameterBlocked;
        Membership(long node,long other,long lastSeen,String kind,String key,int blocked) {
            this.node=node;this.other=other;this.lastSeen=lastSeen;
            this.kind=kind;this.key=key;this.blocked=blocked!=0;parameterBlocked=(blocked&2)!=0;
        }
    }

    public static final class MembershipPage {
        public final List<Membership> rows;
        public final boolean complete;
        MembershipPage(List<Membership> rows,boolean complete) {
            this.rows=Collections.unmodifiableList(rows);this.complete=complete;
        }
    }

    /** Include blocked evidence for reversibility; bound combined keys/transitions. */
    public synchronized MembershipPage inspectMemberships(long id,long now,int limit) {
        return inspectMemberships(id,now,0,limit);
    }

    public synchronized MembershipPage inspectMemberships(long id,long now,int offset,int limit) {
        checkLimit(limit);
        if(offset<0)throw new IllegalArgumentException("Invalid offset");
        List<Membership> rows=new ArrayList<>();
        if(!file.exists())return new MembershipPage(rows,true);
        SQLiteDatabase db=store.getReadableDatabase();
        String cutoff=str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS);
        long keyCount;
        try(Cursor c=db.rawQuery("SELECT count(*) FROM recognition_keys k WHERE k.identity_id=? AND "+activeKey("k"),
                new String[]{str(id),cutoff})) { c.moveToFirst();keyCount=c.getLong(0); }
        try(Cursor c=db.rawQuery("SELECT k.kind,a.value,b.value,d.value,k.last_seen,k.blocked"
                +" FROM recognition_keys k JOIN atoms a ON a.id=k.p1 JOIN atoms b ON b.id=k.p2"
                +" JOIN atoms d ON d.id=k.p3"
                +" WHERE k.identity_id=? AND "+activeKey("k")+" ORDER BY k.kind,k.p1,k.p2,k.p3 LIMIT ? OFFSET ?",
                new String[]{str(id),cutoff,str(limit+1),str(offset)})) {
            while(c.moveToNext()) {
                Kind kind=Kind.fromCode(c.getInt(0));
                String packed=kind.keyArity()==2?pack(c.getString(1),c.getString(2))
                        :pack(c.getString(1),c.getString(2),c.getString(3));
                rows.add(new Membership(id,0,c.getLong(4),kind.name(),packed,c.getInt(5)));
            }
        }
        if(rows.size()<=limit) {
            try(Cursor c=db.rawQuery("SELECT left_id,right_id,kind,last_seen,blocked FROM identity_links"
                    +" WHERE (left_id=? OR right_id=?) AND (last_seen>=? OR "+retainedLink()+")"
                    +" ORDER BY last_seen DESC,left_id,right_id,kind LIMIT ? OFFSET ?",
                    new String[]{str(id),str(id),cutoff,str(limit+1-rows.size()),str(Math.max(0,offset-keyCount))})) {
                while(c.moveToNext())rows.add(new Membership(id,c.getLong(0)==id?c.getLong(1):c.getLong(0),
                        c.getLong(3),c.getString(2),"",c.getInt(4)));
            }
        }
        boolean complete=rows.size()<=limit;
        if(!complete)rows.remove(rows.size()-1);
        return new MembershipPage(rows,complete);
    }

    /** Confirmed edit checks generation and current block state to reject reset/reused IDs or stale dialogs. */
    public synchronized boolean setMembershipBlocked(Membership m,long expectedGeneration,long now,boolean blocked) {
        if(m==null||m.parameterBlocked||expectedGeneration!=generation()||!file.exists()||m.blocked==blocked)return false;
        SQLiteDatabase db=store.getWritableDatabase();
        String cutoff=str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS);
        ContentValues update=new ContentValues();
        update.put("blocked",blocked?1:0);
        String previous=m.blocked?"1":"0";
        if(m.other!=0) {
            boolean changed = db.update("identity_links",update,"left_id=? AND right_id=? AND kind=? AND blocked=? AND (last_seen>=? OR "+retainedLink()+")",
                    new String[]{str(Math.min(m.node,m.other)),str(Math.max(m.node,m.other)),m.kind,previous,cutoff})==1;
            if(changed) invalidateModerationEvidence();
            return changed;
        }
        long[] k=keyRefs(db,null,parseKey(m.kind,m.key));
        boolean changed = db.update("recognition_keys",update,"identity_id=? AND kind=? AND p1=? AND p2=? AND p3=? AND blocked=?"
                        +" AND "+activeKey("recognition_keys"),
                new String[]{str(m.node),str(k[0]),str(k[1]),str(k[2]),str(k[3]),previous,cutoff})==1;
        if(changed) invalidateModerationEvidence();
        return changed;
    }

    /** Render packed evidence; IP1/IP2 are opaque cloak suffixes, not decoded IPs. */
    public static String describeKey(String kindName,String key) {
        Kind kind=Kind.valueOf(kindName);
        if(key.isEmpty())return "";
        String[] parts=unpack(key,kind.keyArity());
        int start=(kind==Kind.ACCOUNT||kind==Kind.NICK_IDENT
                ||kind==Kind.NICK_PROVIDER||kind==Kind.NICK_IP1
                ||kind==Kind.NICK_IP2)?1:0;
        if(kind==Kind.NICK_IP1||kind==Kind.NICK_IP2
                ||kind==Kind.IDENT_IP1||kind==Kind.IDENT_IP2) {
            int n=(kind==Kind.NICK_IP2||kind==Kind.IDENT_IP2)?3:2;
            parts[parts.length-1]=describeSuffix(parts[parts.length-1],n);
        }
        return android.text.TextUtils.join(" + ",Arrays.copyOfRange(parts,start,parts.length));
    }

    private static String describeSuffix(String value,int n) {
        if(value.startsWith("2:")||value.charAt(2)>='6')n++;
        String[] suffix=unpack(value,n);
        return String.join(".",Arrays.copyOfRange(suffix,1,n))+".IP";
    }

    private static void checkLimit(int limit) {
        if(limit<1||limit>512) throw new IllegalArgumentException("Invalid candidate limit");
    }

    /** Reversible rejection of one observed key on one node; later observations do not unblock it. */
    public synchronized void suppressKey(long id,String kind,String key,boolean blocked) {
        if(!file.exists())return;
        SQLiteDatabase db=store.getWritableDatabase();
        long[] k=keyRefs(db,null,parseKey(kind,key));
        db.execSQL("UPDATE recognition_keys SET blocked=(blocked&2)|? WHERE identity_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                new Object[]{blocked?1:0,id,k[0],k[1],k[2],k[3]});
        invalidateModerationEvidence();
    }
    public synchronized void suppressTransition(long from,long to,String kind,boolean blocked) {
        if(!file.exists())return;
        store.getWritableDatabase().execSQL("UPDATE identity_links SET blocked=? WHERE left_id=? AND right_id=? AND kind=?",
                new Object[]{blocked?1:0,Math.min(from,to),Math.max(from,to),kind});
        invalidateModerationEvidence();
    }

    private static int mappingCode(IRCCaseMapping mapping) {
        switch(mapping) {
            case ASCII:return 1;
            case RFC1459:return 2;
            case STRICT_RFC1459:return 3;
            default:throw new IllegalArgumentException("Unknown IRC case mapping");
        }
    }

    private static IRCCaseMapping mappingFromCode(int code) {
        switch(code) {
            case 1:return IRCCaseMapping.ASCII;
            case 2:return IRCCaseMapping.RFC1459;
            case 3:return IRCCaseMapping.STRICT_RFC1459;
            default:throw new IllegalArgumentException("Unknown IRC case mapping code");
        }
    }

    private static String str(long v) { return Long.toString(v); }

    private static void rememberAccount(SQLiteDatabase db,String network,int mapping,long account,
                                        long first,long last) {
        if(updateRows(db,"UPDATE account_anchors SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                + " WHERE network=? AND mapping=? AND account=?",first,last,network,mapping,account)==0)
            db.execSQL("INSERT INTO account_anchors(network,mapping,account,first_seen,last_seen)"
                    + " VALUES(?,?,?,?,?)",new Object[]{network,mapping,account,first,last});
    }

    /** Stable account reference; does not imply continuity with any expired mask. */
    public synchronized AccountAnchor findAccountAnchor(String network,
            IRCCaseMapping mapping,String account) {
        if(!file.exists())return null;
        return lookupAccountAnchor(store.getReadableDatabase(),network,mapping,account);
    }

    // Pin retains all node evidence for real PVT owner; not recognition evidence.
    private static String pinned(String id) {
        return "(EXISTS(SELECT 1 FROM private_history_pins pp WHERE pp.identity_id="+id
                +") OR EXISTS(SELECT 1 FROM recognition_keys pk CROSS JOIN identities pt ON pt.id=pk.identity_id"
                +" CROSS JOIN atoms pm ON pm.id=pk.p1 CROSS JOIN account_anchors px ON px.network=pt.network"
                +" AND px.account=pk.p2 AND px.mapping=CASE pm.value WHEN 'ASCII' THEN 1 WHEN 'RFC1459' THEN 2 WHEN 'STRICT_RFC1459' THEN 3 END"
                +" CROSS JOIN private_account_pins pr ON pr.account_id=px.id WHERE pk.identity_id="+id+" AND pk.kind=1))";
    }
    private static String activeKey(String alias) {
        return "("+alias+".last_seen>=? OR "+pinned(alias+".identity_id")+")";
    }
    private long privateOwnerId(String owner,String kind) {
        String instance=archiveInstance();
        if(instance==null||owner==null||!owner.startsWith(instance+"/"+kind+"/"))return 0;
        try {return Long.parseLong(owner.substring((instance+"/"+kind+"/").length()));}
        catch(NumberFormatException e) {return 0;}
    }
    /** Persist verified isolated live continuity, not nickname guesses; message rows/IDs unchanged. */
    synchronized boolean linkPrivateSession(String server,String session,String owner) {
        if(session==null||!session.startsWith("session/")||server==null
                ||(privateOwnerId(owner,"node")<=0&&privateOwnerId(owner,"account")<=0))return false;
        SQLiteDatabase db=store.getWritableDatabase();
        db.beginTransaction();
        try {
            db.execSQL("INSERT OR IGNORE INTO private_session_links(server,session,owner) VALUES(?,?,?)",
                    new Object[]{server,session,owner});
            if(!owner.equals(privateSessionTarget(session)))return false;
            pinPrivateOwner(server,owner);
            db.setTransactionSuccessful();
            return true;
        } finally {db.endTransaction();}
    }

    synchronized String privateSessionTarget(String session) {
        if(!file.exists())return null;
        try(Cursor c=store.getReadableDatabase().rawQuery(
                "SELECT owner FROM private_session_links WHERE session=?",new String[]{session})) {
            return c.moveToFirst()?c.getString(0):null;
        }
    }

    synchronized PrivateHistoryScope withPrivateSessions(
            PrivateHistoryScope scope) {
        if(!file.exists())return scope;
        Set<String> owners=new LinkedHashSet<>(scope.visibleOwners);
        SQLiteDatabase db=store.getReadableDatabase();
        for(int i=0;i<scope.visibleOwners.size();i+=128) {
            List<String> batch=scope.visibleOwners.subList(i,Math.min(i+128,scope.visibleOwners.size()));
            try(Cursor c=db.rawQuery("SELECT session FROM private_session_links WHERE owner IN("
                    +String.join(",",Collections.nCopies(batch.size(),"?"))+")",batch.toArray(new String[0]))) {
                while(c.moveToNext())owners.add(c.getString(0));
            }
        }
        return new PrivateHistoryScope(scope.owner,owners,scope.colorId);
    }

    public synchronized void pinPrivateOwner(String server,String owner) {
        if(owner!=null&&owner.startsWith("session/")) {
            String target=privateSessionTarget(owner);
            if(target==null)return;
            owner=target;
        }
        long account=privateOwnerId(owner,"account");
        if(account>0) {
            if(updateRows(store.getWritableDatabase(),"INSERT OR IGNORE INTO private_account_pins(server,account_id)"
                    +" SELECT ?,id FROM account_anchors WHERE id=?",server,account)>0)
                invalidateModerationEvidence();
            return;
        }
        long id=privateOwnerId(owner,"node");
        if(id<=0)return;
        // Newly retained edge can connect components; existing pins do not change graph.
        SQLiteDatabase db=store.getWritableDatabase();
        try(Cursor c=db.rawQuery("SELECT 1 FROM private_history_pins WHERE server=? AND identity_id=?",
                new String[]{server,str(id)})) {
            if(c.moveToFirst())return;
        }
        clearComponents();
        // A PVT owner remains an owner even if its recognition keys are blocked or absent.
        db.execSQL("INSERT OR IGNORE INTO private_history_pins(server,identity_id)"
                +" SELECT ?,id FROM identities WHERE id=?",
                new Object[]{server,id});
    }
    public synchronized void reconcilePrivateOwners(String server,Set<String> owners) {
        if(!file.exists())return;
        SQLiteDatabase db=store.getWritableDatabase();
        Set<Long> keep=new HashSet<>(),keepAccounts=new HashSet<>();
        java.util.List<String> obsoleteSessions=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT session FROM private_session_links WHERE server=?",new String[]{server})) {
            while(c.moveToNext())if(!owners.contains(c.getString(0)))obsoleteSessions.add(c.getString(0));
        }
        for(String original:owners) {
            String owner=original.startsWith("session/")?privateSessionTarget(original):original;
            long id=privateOwnerId(owner,"node");if(id>0)keep.add(id);
            long account=privateOwnerId(owner,"account");if(account>0)keepAccounts.add(account);
        }
        List<Long> remove=new ArrayList<>(),removeAccounts=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT identity_id FROM private_history_pins WHERE server=?",new String[]{server})) {
            while(c.moveToNext())if(!keep.contains(c.getLong(0)))remove.add(c.getLong(0));
        }
        try(Cursor c=db.rawQuery("SELECT account_id FROM private_account_pins WHERE server=?",new String[]{server})) {
            while(c.moveToNext())if(!keepAccounts.contains(c.getLong(0)))removeAccounts.add(c.getLong(0));
        }
        db.beginTransaction();
        try {
            for(String session:obsoleteSessions)db.delete("private_session_links","server=? AND session=?",new String[]{server,session});
            for(long id:remove)db.delete("private_history_pins","server=? AND identity_id=?",new String[]{server,str(id)});
            for(long id:removeAccounts)db.delete("private_account_pins","server=? AND account_id=?",new String[]{server,str(id)});
            for(String owner:owners)pinPrivateOwner(server,owner);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
        if(!remove.isEmpty()||!removeAccounts.isEmpty())invalidateModerationEvidence();
        if(!remove.isEmpty()||!removeAccounts.isEmpty())lastPrune=0;
    }

    public synchronized Set<String> privateOwnerServers() {
        Set<String> servers=new HashSet<>();
        if(!file.exists())return servers;
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT server FROM private_history_pins UNION SELECT server FROM private_account_pins UNION SELECT server FROM private_session_links",null)) {
            while(c.moveToNext())servers.add(c.getString(0));
        }
        return servers;
    }

    /** Inventory stored owners before old account expiry; new archives already have authoritative pins. */
    public synchronized boolean needsAccountPinInventory() {
        return file.exists() && !accountPinInventoryReady(store.getReadableDatabase());
    }

    public synchronized boolean needsQuotaPinInventory() {
        return file.exists() && (IdentityArchiveSettings.sizeLimitMb(context)>0
                ||IdentityArchiveSettings.expiryDays(context)>0) && !quotaPinInventoryReady;
    }

    public synchronized void finishQuotaPinInventory(String expectedInstance,long expectedGeneration) {
        if(expectedGeneration==generation()&&expectedInstance!=null
                &&expectedInstance.equals(archiveInstance()))quotaPinInventoryReady=true;
    }

    public synchronized boolean finishPrivateInventory(String expectedInstance,long expectedGeneration) {
        if(expectedGeneration!=generation()||expectedInstance==null||!expectedInstance.equals(archiveInstance()))return false;
        finishAccountPinInventory(expectedInstance);
        quotaPinInventoryReady=true;
        return true;
    }

    private static boolean accountPinInventoryReady(SQLiteDatabase db) {
        try(Cursor c=db.rawQuery("SELECT account_pins_ready FROM identity_metadata WHERE id=1",null)) {
            return c.moveToFirst() && c.getInt(0)==1;
        }
    }

    public synchronized void finishAccountPinInventory(String expectedInstance) {
        if(expectedInstance==null||!expectedInstance.equals(archiveInstance()))return;
        store.getWritableDatabase().execSQL("UPDATE identity_metadata SET account_pins_ready=1 WHERE id=1");
        lastPrune=0;
    }


    private static String retainedLink() {
        return "("+pinned("identity_links.left_id")+" AND "+pinned("identity_links.right_id")+")";
    }

    private static String accountUnpinned() {
        return " AND id NOT IN(SELECT account_id FROM private_account_pins)"
                +" AND NOT EXISTS(SELECT 1 FROM private_history_pins p"
                +" JOIN observed_nodes o ON o.identity_id=p.identity_id"
                +" JOIN identities t ON t.id=o.identity_id"
                +" JOIN recognition_keys k ON k.identity_id=o.identity_id AND k.kind=1"
                +" WHERE t.network=account_anchors.network AND o.mapping=account_anchors.mapping"
                +" AND k.p2=account_anchors.account)";
    }

    private static final String ACCOUNT_ANCHOR_SELECT="SELECT x.id,x.network,x.mapping,a.value,x.first_seen,x.last_seen"
            +" FROM account_anchors x JOIN atoms a ON a.id=x.account";

    public synchronized AccountAnchor readAccountAnchor(long id) {
        if(id<=0||!file.exists())return null;
        try(Cursor c=store.getReadableDatabase().rawQuery(ACCOUNT_ANCHOR_SELECT+" WHERE x.id=?",
                new String[]{str(id)})) {
            if(c.moveToFirst())return new AccountAnchor(c);
        }
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT x.id,x.network,x.mapping,a.value,x.first_seen,x.last_seen"
                +" FROM archived_account_anchors x JOIN atoms a ON a.id=x.account WHERE x.id=?",new String[]{str(id)})) {
            return c.moveToFirst()?new AccountAnchor(c):null;
        }
    }

    private static AccountAnchor lookupAccountAnchor(SQLiteDatabase db,String network,
            IRCCaseMapping mapping,String account) {
        network=clean(network,256);
        account=clean(account,64);
        if(mapping==null||network.isEmpty()||!authenticated(account))return null;
        account=fold(account,mapping);
        try(Cursor c=db.rawQuery(ACCOUNT_ANCHOR_SELECT+" WHERE x.network=? AND x.mapping=? AND a.value=?",
                new String[]{network,str(mappingCode(mapping)),account})) {
            return c.moveToFirst()?new AccountAnchor(c):null;
        }
    }

    public String[] historicalAppearance(Sample s,long from,long to){return historicalAppearance(s,from,to,true);}

    /** Recover only the historical identity color; avatars use the account stored with each message. */
    public synchronized String[] historicalAppearance(Sample s,long from,long to,boolean color){
        if(!s.valid()||!file.exists()||from>s.at||to<s.at||from<System.currentTimeMillis()
                -IdentityArchiveSettings.retentionDays(context)*DAY_MS)return null;
        SQLiteDatabase db=store.getReadableDatabase();
        MaskRef mask=readMask(db,s);
        try(Cursor c=db.rawQuery("SELECT a.identity_id,raw.value,folded.value,EXISTS("
                +"SELECT 1 FROM recognition_keys k JOIN atoms mapping ON mapping.id=k.p1"
                +" WHERE k.identity_id=a.identity_id AND k.kind=1 AND k.p2=a.account_key"
                +" AND mapping.value=? AND k.blocked=0 AND k.first_seen<=? AND k.last_seen>=?),a.first_seen,a.last_seen"
                +" FROM identity_aliases a JOIN observed_nodes o ON o.identity_id=a.identity_id"
                +" JOIN atoms raw ON raw.id=o.account JOIN atoms folded ON folded.id=a.account_key"
                +" WHERE a.mask_id=? AND a.nick_key=? AND a.first_seen<=? AND a.last_seen>=?",
                new String[]{s.mapping.name(),str(from),str(to),str(mask.id),str(mask.nick),str(to),str(from)})){
            if(!c.moveToFirst())return null;
            long id=c.getLong(0);String account=c.getString(1),folded=c.getString(2);
            boolean valid=c.getInt(3)==1&&authenticated(account)&&fold(account,s.mapping).equals(folded);
            if(c.getLong(4)>from||c.getLong(5)<to||c.moveToNext()
                    ||(!s.account.isEmpty()&&!accountKey(s).equals(folded)))return null;
            if(from!=to&&!valid&&!folded.isEmpty())return null;
            long colorId=color?appearanceColorId(id):0;
            return new String[]{null,colorId==0?null:Long.toString(colorId)};
        }
    }

    /** Shared technical data is not an identity ownership rule. */
    private static final class MaskRef {
        final long id,nick;
        MaskRef(long id,long nick){this.id=id;this.nick=nick;}
    }

    private static List<String> maskKey(Sample s){
        return Arrays.asList(s.network,s.mapping.name(),fold(s.nick,s.mapping),s.ident,s.host.toLowerCase(java.util.Locale.ROOT));
    }
    private MaskRef readMask(SQLiteDatabase db,Sample s){
        checkLiveGeneration();
        List<String> key=maskKey(s);
        MaskRef mask=committedMasks.get(key);
        if(mask==null){
            mask=maskRef(db,null,s);
            if(mask.id>0&&mask.nick>0)committedMasks.put(key,mask);
        }
        return mask;
    }
    private static MaskRef maskRef(SQLiteDatabase db,Map<String,Long> batch,Sample s) {
        return maskRef(db,batch,s.network,mappingCode(s.mapping),
                fold(s.nick,s.mapping),s.ident,s.host.toLowerCase(java.util.Locale.ROOT));
    }

    private static MaskRef maskRef(SQLiteDatabase db,Map<String,Long> batch,String network,
                                   int mapping,String foldedNick,String ident,String host) {
        if(batch==null) {
            // Read-only lookup: unknown strings do not create atoms.
            try(Cursor c=db.rawQuery("SELECT t.id,n.id FROM technical_masks t"
                    + " JOIN atoms net ON net.id=t.network JOIN atoms i ON i.id=t.ident"
                    + " JOIN atoms h ON h.id=t.host CROSS JOIN atoms n"
                    + " WHERE net.value=? AND t.mapping=? AND i.value=? AND h.value=? AND n.value=?",
                    new String[]{network,str(mapping),ident,host,foldedNick})) {
                return c.moveToFirst()?new MaskRef(c.getLong(0),c.getLong(1)):new MaskRef(0,0);
            }
        }
        long net=atom(db,batch,network),i=atom(db,batch,ident),h=atom(db,batch,host),n=atom(db,batch,foldedNick);
        try(Cursor c=db.rawQuery("SELECT id FROM technical_masks WHERE network=? AND mapping=? AND ident=? AND host=?",
                new String[]{str(net),str(mapping),str(i),str(h)})) {
            if(c.moveToFirst())return new MaskRef(c.getLong(0),n);
        }
        ContentValues values=new ContentValues();
        values.put("network",net);values.put("mapping",mapping);
        values.put("ident",i);values.put("host",h);
        return new MaskRef(db.insertOrThrow("technical_masks",null,values),n);
    }
    private static String accountKey(Sample s) {
        return authenticated(s.account)?fold(s.account,s.mapping):"";
    }
    /** One exact-mask resolver; scope is transient live hint, not persistent identity key. */
    private long resolveNode(SQLiteDatabase db,Sample s,MaskRef mask,long cutoff,long hint,boolean readOnly) {
        String account=accountKey(s);
        if(hint<=0&&!s.sessionScope.isEmpty()) {
            Long live=liveScopes.get(s.sessionScope);
            if(live!=null)hint=live;
        }
        // Authenticated exact matches do not depend on the session hint.
        String hintedAccount=account.isEmpty()?compatibleAccount(db,hint,s,cutoff):null;
        long exact=0,anonymous=0,only=0,hintedMatch=0;
        int owners=0;
        try(Cursor rows=db.rawQuery("SELECT a.identity_id,k.value FROM identity_aliases a"
                + " JOIN atoms k ON k.id=a.account_key JOIN observed_nodes o ON o.identity_id=a.identity_id"
                + " WHERE a.mask_id=? AND a.nick_key=? AND (a.last_seen>=? OR "+pinned("a.identity_id")+") AND (o.last_seen>=? OR "+pinned("o.identity_id")+")",
                new String[]{str(mask.id),str(mask.nick),str(cutoff),str(cutoff)})) {
            while(rows.moveToNext()) {
                long id=rows.getLong(0);String known=rows.getString(1);
                owners++;only=id;
                if(known.isEmpty())anonymous=id;
                if(!account.isEmpty()&&account.equals(known))exact=id;
                if(hintedAccount!=null&&hintedAccount.equals(known))hintedMatch=id;
            }
        }
        if(exact>0)return exact;
        if(!account.isEmpty()) {
            if(readOnly)return 0; // the new account must be committed
            if(anonymous>0)return anonymous;
            if(owners>0)return 0;
        } else {
            if(hintedMatch>0)return hintedMatch;
            if(hintedAccount!=null&&!hintedAccount.isEmpty()&&owners>0) {
                // Verified rename adds alias to live owner even if nick previously belonged elsewhere.
                return readOnly?0:hint;
            }
            if(anonymous>0)return anonymous;
            if(owners==1)return only;
            // Keep unknown-account evidence neutral; OR keys join its component.
            if(owners>1)return keys(s).isEmpty()?AMBIGUOUS:0;
        }
        if(!readOnly&&(account.isEmpty()?hintedAccount!=null:compatibleAccount(db,hint,s,cutoff)!=null))return hint;
        return 0;
    }
    private static String compatibleAccount(SQLiteDatabase db,long id,Sample s,long cutoff) {
        if(id<=0)return null;
        try(Cursor row=db.rawQuery("SELECT x.network,o.mapping,i.value,h.value,a.value FROM observed_nodes o"
                + " JOIN identities x ON x.id=o.identity_id JOIN atoms i ON i.id=o.ident"
                + " JOIN atoms h ON h.id=o.host JOIN atoms a ON a.id=o.account_key"
                + " WHERE o.identity_id=? AND (o.last_seen>=? OR "+pinned("o.identity_id")+")",new String[]{str(id),str(cutoff)})) {
            if(!row.moveToFirst()||!s.network.equals(row.getString(0))||row.getInt(1)!=mappingCode(s.mapping)
                    ||!s.ident.equals(row.getString(2))||!s.host.equalsIgnoreCase(row.getString(3)))return null;
            String incoming=accountKey(s),known=row.getString(4);
            return incoming.isEmpty()||known.isEmpty()||incoming.equals(known)?known:null;
        }
    }

    private static Key parseKey(String name,String packed) {
        Kind kind=Kind.valueOf(name);
        return new Key(kind,unpack(packed,kind.keyArity()));
    }

    private static long[] keyRefs(SQLiteDatabase db,Map<String,Long> batch,Key key) {
        String[] parts=key.parts;
        String third=parts.length==3?parts[2]:"";
        int code=key.kind.code;
        if(batch!=null)return new long[]{code,atom(db,batch,parts[0]),atom(db,batch,parts[1]),atom(db,batch,third)};
        // Three indexed atom lookups, one cursor and no writes on a miss.
        try(Cursor c=db.rawQuery("SELECT (SELECT id FROM atoms WHERE value=?),"
                +"(SELECT id FROM atoms WHERE value=?),(SELECT id FROM atoms WHERE value=?)",
                new String[]{parts[0],parts[1],third})) {
            c.moveToFirst();
            return new long[]{code,c.isNull(0)?0:c.getLong(0),
                    c.isNull(1)?0:c.getLong(1),c.isNull(2)?0:c.getLong(2)};
        }
    }

    private static long atom(SQLiteDatabase db, Map<String, Long> batch, String value) {
        Long found = batch.get(value);
        if (found != null) return found;
        long id;
        try(Cursor c=db.rawQuery("SELECT id FROM atoms WHERE value=?",new String[]{value})) {
            id=c.moveToFirst()?c.getLong(0):0;
        }
        if(id==0) {
            ContentValues row=new ContentValues();
            row.put("value",value);
            id=db.insertOrThrow("atoms",null,row);
        }
        batch.put(value,id);
        return id;
    }

    private static int updateRows(SQLiteDatabase db,String sql,Object... args) {
        try(android.database.sqlite.SQLiteStatement statement=db.compileStatement(sql)) {
            for(int i=0;i<args.length;i++)
                android.database.DatabaseUtils.bindObjectToProgram(statement,i+1,args[i]);
            return statement.executeUpdateDelete();
        }
    }

    /** Recent names from verified nodes, batched and bounded only for local log; recognition/aliases unchanged. */
    public synchronized List<String> recentModerationAliases(List<Long> nodes, String currentNick,
                                                              long now, int budget) {
        if (budget <= 0 || nodes.isEmpty() || !file.exists()) return Collections.emptyList();
        SQLiteDatabase db = store.getReadableDatabase();
        Map<String,Long> recent = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        java.util.Comparator<Map.Entry<String,Long>> order = (a,b) -> {
            int byTime = Long.compare(b.getValue(),a.getValue());
            return byTime != 0 ? byTime : a.getKey().compareToIgnoreCase(b.getKey());
        };
        for (int i=0;i<nodes.size();i+=250) {
            List<Long> batch=nodes.subList(i,Math.min(i+250,nodes.size()));
            List<String> args=new ArrayList<>();
            args.add(str(now-DAY_MS));args.add(str(now));args.add(currentNick);
            for (Long node:batch) args.add(str(node));
            String marks=String.join(",",Collections.nCopies(batch.size(),"?"));
            try (Cursor c=db.rawQuery("SELECT n.value,MAX(a.last_seen) AS seen FROM identity_aliases a"
                    +" JOIN atoms n ON n.id=a.nick WHERE a.last_seen>? AND a.last_seen<=?"
                    +" AND n.value COLLATE NOCASE<>? AND a.identity_id IN ("+marks+")"
                    +" GROUP BY n.value ORDER BY seen DESC,n.value COLLATE NOCASE,n.value",
                    args.toArray(new String[0]))) {
                int distinct=0;
                Set<String> batchNames=new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                while (distinct<budget && c.moveToNext()) {
                    String name=c.getString(0);
                    if (name.equalsIgnoreCase(currentNick) || !name.matches("[^\\s/:\\p{Cntrl}]{1,64}")
                            || name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>budget
                            || !batchNames.add(name)) continue;
                    distinct++;
                    Long old=recent.get(name);
                    if (old==null || c.getLong(1)>old) {
                        recent.remove(name);recent.put(name,c.getLong(1));
                    }
                }
            }
            List<Map.Entry<String,Long>> sorted=new ArrayList<>(recent.entrySet());
            sorted.sort(order);
            for (int j=budget;j<sorted.size();j++) recent.remove(sorted.get(j).getKey());
        }
        List<Map.Entry<String,Long>> sorted=new ArrayList<>(recent.entrySet());
        sorted.sort(order);
        List<String> result=new ArrayList<>();
        for (Map.Entry<String,Long> entry:sorted) result.add(entry.getKey());
        return result;
    }

    public synchronized boolean retained(long id) {
        return file.exists()&&android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),
                "SELECT "+pinned("?1"),new String[]{str(id)})!=0;
    }

    public synchronized Snapshot readIdentity(long id) {
        Snapshot hit=cache.get(id);
        if(hit!=null)return hit;
        Snapshot snapshot=readSnapshot(id);
        if(snapshot==null)return null;
        int bytes=snapshot.estimatedBytes();
        if(bytes<=CACHE_BYTES) {
            cache.put(id,snapshot);
            cacheBytes+=bytes;
            Iterator<Map.Entry<Long, Snapshot>> it=cache.entrySet().iterator();
            while((cache.size()>CACHE_IDENTITIES||cacheBytes>CACHE_BYTES)&&it.hasNext()) {
                cacheBytes-=it.next().getValue().estimatedBytes();
                it.remove();
            }
        }
        return snapshot;
    }

    private Snapshot readSnapshot(long id) {
        if(!file.exists())return null;
        // PK lookup needs no pagination; retained link-only node may lack mask.
        try(Cursor c=store.getReadableDatabase().rawQuery(
                "SELECT n.value,i.value,h.value,a.value,t.first_seen,m.last_seen,t.network,t.last_seen,m.identity_id"
                +" FROM identities t LEFT JOIN observed_nodes m ON m.identity_id=t.id"
                +" LEFT JOIN atoms n ON n.id=m.nick LEFT JOIN atoms i ON i.id=m.ident"
                +" LEFT JOIN atoms h ON h.id=m.host LEFT JOIN atoms a ON a.id=m.account WHERE t.id=?",
                new String[]{str(id)})) {
            return c.moveToFirst()?new Snapshot(id,c):null;
        }
    }

    public synchronized List<Mask> readMasks(long id, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > BATCH_LIMIT) throw new IllegalArgumentException("Invalid page");
        Snapshot snapshot=offset==0?readSnapshot(id):null;
        return snapshot==null?Collections.emptyList():snapshot.masks;
    }

    private void invalidate(long id) {
        Snapshot old = cache.remove(id);
        if (old != null) cacheBytes -= old.estimatedBytes();
    }

    private void clearCache() {
        cache.clear();
        cacheBytes = 0;
    }

    /** Periodic retention; physical compaction is reserved for offline or explicit work. */
    public void maintain(long now, boolean force) {maintain(now,force,force);}

    public synchronized void maintain(long now,boolean force,boolean compact) {
        try (io.mrarm.irc.config.RestoreSafety.Maintenance lease =
                     io.mrarm.irc.config.RestoreSafety.tryMaintenance(context)) {
            if (lease == null) return;
            long start=android.os.SystemClock.elapsedRealtime();
            maintainLocked(now, force, compact);
            long elapsed=android.os.SystemClock.elapsedRealtime()-start;
            if(elapsed>=1000) Log.i("IdentityArchive","Maintenance ms="+elapsed+" compactAllowed="+compact);
        }
    }

    private void maintainLocked(long now, boolean force,boolean compact) {
        if (now <= 0) throw new IllegalArgumentException("Invalid timestamp");
        if (!file.exists() || (!force && lastPrune != 0 && now >= lastPrune && now-lastPrune < DAY_MS)) return;
        // A newly enabled quota must not prune even by age before legacy PVT owners are inventoried.
        if((IdentityArchiveSettings.sizeLimitMb(context)>0||IdentityArchiveSettings.expiryDays(context)>0)
                &&!quotaPinInventoryReady)return;
        long cutoff = IdentityArchiveSettings.archiveCutoff(context,now);
        long accountCutoff = now - IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        // Retention can delete and later reuse dictionary IDs.
        committedAtoms.clear();committedMasks.clear();
        SQLiteDatabase db = store.getWritableDatabase();
        pruneBefore(db,cutoff,accountCutoff);
        boolean retrySizeLimit=enforceSizeLimit(db,now);
        // Serialized worker maintenance only; small holes are reused by SQLite.
        try {
            if(compact&&SQLiteCompactionPolicy.shouldCompact(db))
                db.execSQL("VACUUM");
        } catch(android.database.sqlite.SQLiteException e) {
            Log.w("IdentityArchive","Compaction deferred; freed pages remain reusable",e);
        }
        clearCache();
        clearComponents();
        // Continue a bounded quota pass after an hour when eligible old rows remain.
        lastPrune = retrySizeLimit ? Math.max(1,now-DAY_MS+3_600_000L) : now;
    }

    /** Reuse the same pin-aware deletion for age and size maintenance. */
    private void pruneBefore(SQLiteDatabase db,long cutoff,long accountCutoff) {
        db.beginTransaction();
        try {
            db.delete("observed_nodes","last_seen < ? AND NOT "+pinned("observed_nodes.identity_id"),new String[]{str(cutoff)});
            db.delete("recognition_keys","last_seen < ? AND NOT "
                    +pinned("recognition_keys.identity_id"),new String[]{str(cutoff)});
            db.delete("identity_aliases","last_seen < ? AND NOT "+pinned("identity_aliases.identity_id"),new String[]{str(cutoff)});
            db.delete("identity_real_names","last_seen < ? AND NOT "+pinned("identity_real_names.identity_id"),new String[]{str(cutoff)});
            // PVT-pinned keys and aliases survive until their last reference is removed.
            db.delete("identity_links","last_seen < ? AND NOT "+retainedLink(),new String[]{str(cutoff)});
            db.execSQL("DELETE FROM identities WHERE last_seen < ?"
                    + " AND id NOT IN (SELECT identity_id FROM observed_nodes)"
                    + " AND id NOT IN (SELECT left_id FROM identity_links UNION SELECT right_id FROM identity_links)",
                    new Object[]{cutoff});
            if(accountPinInventoryReady(db)) {
                // Account-owned PVT pins its ID; node-owned PVT may retain verified account evidence.
                String unpinned=accountUnpinned();
                // Expired recognition anchors stay searchable until archive expiry.
                db.execSQL("INSERT INTO archived_account_anchors(id,network,mapping,account,first_seen,last_seen)"
                        +" SELECT id,network,mapping,account,first_seen,last_seen FROM account_anchors"
                        +" WHERE last_seen<? AND last_seen>=?"+unpinned,new Object[]{accountCutoff,cutoff});
                db.execSQL("DELETE FROM account_anchors WHERE last_seen<?"+unpinned,
                        new Object[]{Math.max(cutoff,accountCutoff)});
            }
            db.delete("archived_account_anchors","last_seen<?",new String[]{str(cutoff)});
            db.delete("unassigned_observations","last_seen<?",new String[]{str(cutoff)});
            db.execSQL("DELETE FROM technical_masks WHERE id NOT IN (SELECT mask_id FROM identity_aliases UNION SELECT mask_id FROM unassigned_observations)");
            db.execSQL("DELETE FROM atoms WHERE id NOT IN (SELECT nick FROM observed_nodes UNION SELECT ident FROM observed_nodes"
                    + " UNION SELECT host FROM observed_nodes UNION SELECT account FROM observed_nodes"
                    + " UNION SELECT account_key FROM observed_nodes UNION SELECT p1 FROM recognition_keys"
                    + " UNION SELECT p2 FROM recognition_keys UNION SELECT p3 FROM recognition_keys UNION SELECT atom FROM parameter_blocks"
                    + " UNION SELECT nick FROM identity_aliases UNION SELECT nick_key FROM identity_aliases"
                    + " UNION SELECT real_name FROM identity_real_names"
                    + " UNION SELECT account_key FROM identity_aliases UNION SELECT network FROM technical_masks"
                    + " UNION SELECT ident FROM technical_masks UNION SELECT host FROM technical_masks"
                    + " UNION SELECT account FROM account_anchors UNION SELECT account FROM archived_account_anchors)");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private boolean enforceSizeLimit(SQLiteDatabase db,long now) {
        long limit=(long)IdentityArchiveSettings.sizeLimitMb(context)*1024*1024;
        if(limit==0||!accountPinInventoryReady(db)||!quotaPinInventoryReady)return false;
        long recent=Math.max(0,now-DAY_MS);
        // Bounded work: one oldest timestamp per pass. PVT-pinned evidence is never a candidate.
        for(int pass=0;pass<16&&SQLiteCompactionPolicy.occupiedBytes(db)>limit;pass++) {
            long oldest;
            try(Cursor c=db.rawQuery("SELECT min(stamp) FROM (SELECT last_seen stamp FROM observed_nodes WHERE last_seen<? AND NOT "
                    +pinned("observed_nodes.identity_id")
                    +" UNION ALL SELECT last_seen FROM identity_real_names WHERE last_seen<? AND NOT "
                    +pinned("identity_real_names.identity_id")
                    +" UNION ALL SELECT last_seen FROM account_anchors WHERE last_seen<?"+accountUnpinned()
                    +" UNION ALL SELECT last_seen FROM archived_account_anchors WHERE last_seen<?"
                    +" UNION ALL SELECT last_seen FROM unassigned_observations WHERE last_seen<?)",
                    new String[]{str(recent),str(recent),str(recent),str(recent),str(recent)})) {
                if(!c.moveToFirst()||c.isNull(0))return false;
                oldest=c.getLong(0);
            }
            pruneBefore(db,oldest+1,oldest+1);
        }
        return SQLiteCompactionPolicy.occupiedBytes(db)>limit;
    }

    /** Worker-only consistent snapshot. The archive monitor excludes concurrent writers. */
    public synchronized void snapshotTo(File destination) throws java.io.IOException {
        if(destination==null||!file.isFile())throw new java.io.IOException("Identity archive does not exist");
        if(destination.getCanonicalFile().equals(file.getCanonicalFile()))
            throw new java.io.IOException("Snapshot destination is the live archive");
        SQLiteDatabase database=store.getWritableDatabase();
        if(database.inTransaction())throw new java.io.IOException("Identity archive transaction is active");
        if(database.isWriteAheadLoggingEnabled()) {
            try(Cursor checkpoint=database.rawQuery("PRAGMA wal_checkpoint(FULL)",null)) {
                if(!checkpoint.moveToFirst()||checkpoint.getInt(0)!=0
                        ||checkpoint.getInt(1)!=checkpoint.getInt(2))
                    throw new java.io.IOException("Identity archive checkpoint is incomplete");
            } catch(android.database.sqlite.SQLiteException error) {
                throw new java.io.IOException("Identity archive checkpoint failed",error);
            }
        }
        try(java.io.InputStream input=new java.io.FileInputStream(file);
            java.io.FileOutputStream output=new java.io.FileOutputStream(destination)) {
            byte[] buffer=new byte[32768];int count;
            while((count=input.read(buffer))!=-1)output.write(buffer,0,count);
            output.getFD().sync();
        }
    }

    /** Replace a validated snapshot atomically while discarding pre-import queued writes. */
    public synchronized void replaceFrom(File staged,Set<String> historyOwners) throws java.io.IOException {
        if(!IdentityArchiveImport.importing())throw new java.io.IOException("Import guard is not active");
        if(historyOwners==null)throw new java.io.IOException("Private history inventory is required");
        IdentityArchiveImport.validate(staged);
        if(!staged.getParentFile().getCanonicalFile().equals(file.getParentFile().getCanonicalFile())
                ||staged.getCanonicalFile().equals(file.getCanonicalFile()))
            throw new java.io.IOException("Invalid archive staging location");
        try(io.mrarm.irc.config.RestoreSafety.Maintenance lease=
                    io.mrarm.irc.config.RestoreSafety.tryMaintenance(context)) {
            if(lease==null)throw new java.io.IOException("Restore or maintenance is active");
            invalidatePending();
            try {
                reconcileImportedIds(staged,historyOwners);
                close();
                for(String suffix:new String[]{"-wal","-shm","-journal"}) {
                    if(new File(file.getPath()+suffix).exists())
                        throw new java.io.IOException("Identity archive sidecar remains open");
                    if(new File(staged.getPath()+suffix).exists())
                        throw new java.io.IOException("Import snapshot has unexpected sidecars");
                }
                java.nio.file.Files.move(staged.toPath(),file.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {invalidatePending();}
        }
    }

    /** A restored older snapshot must not reuse IDs present in newer local PVT owners. */
    private void reconcileImportedIds(File staged,Set<String> historyOwners) throws java.io.IOException {
        String current=file.isFile()?archiveInstance():null;
        try(SQLiteDatabase incoming=SQLiteDatabase.openDatabase(staged.getPath(),null,
                SQLiteDatabase.OPEN_READWRITE|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            String imported;
            try(Cursor c=incoming.rawQuery("SELECT instance FROM identity_metadata WHERE id=1",null)) {
                if(!c.moveToFirst())throw new java.io.IOException("Missing archive identity");
                imported=c.getString(0);
            }
            boolean same=current!=null&&current.equals(imported);
            // Staging must remain a single file even when only high-water marks change.
            try(Cursor c=incoming.rawQuery("PRAGMA journal_mode=DELETE",null)) {
                if(!c.moveToFirst()||!"delete".equalsIgnoreCase(c.getString(0)))
                    throw new java.io.IOException("Unable to prepare staged archive");
            }
            long nodeHigh=0,accountHigh=0;
            // Retired account IDs must remain reserved even on a different installation.
            try(Cursor c=incoming.rawQuery("SELECT coalesce(max(id),0) FROM archived_account_anchors",null)) {
                if(c.moveToFirst())accountHigh=c.getLong(0);
            }
            incoming.execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name='account_anchors'",new Object[]{accountHigh});
            incoming.execSQL("INSERT INTO sqlite_sequence(name,seq) SELECT 'account_anchors',?"
                    +" WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name='account_anchors')",new Object[]{accountHigh});
            for(String owner:historyOwners) {
                if(owner==null)continue;
                String nodePrefix=imported+"/node/",accountPrefix=imported+"/account/";
                boolean node=owner.startsWith(nodePrefix),account=owner.startsWith(accountPrefix);
                if(node||account) {
                    if(!same)throw new IdentityArchiveImport.PrivateHistoryConflict("Local history uses imported namespace");
                    long id;
                    try {id=Long.parseLong(owner.substring((node?nodePrefix:accountPrefix).length()));}
                    catch(NumberFormatException error) {throw new IdentityArchiveImport.PrivateHistoryConflict("Invalid private history owner");}
                    if(id<=0||id==Long.MAX_VALUE)throw new IdentityArchiveImport.PrivateHistoryConflict("Invalid private history ID");
                    if(node)nodeHigh=Math.max(nodeHigh,id);else accountHigh=Math.max(accountHigh,id);
                    if(account)try(Cursor c=incoming.rawQuery("SELECT 1 FROM archived_account_anchors WHERE id=?",new String[]{str(id)})) {
                        if(c.moveToFirst())throw new IdentityArchiveImport.PrivateHistoryConflict("Private history refers to a retired account");
                    }
                    String table=node?"identities":"account_anchors";
                    boolean importedHas;
                    try(Cursor c=incoming.rawQuery("SELECT 1 FROM "+table+" WHERE id=?",new String[]{str(id)})) {importedHas=c.moveToFirst();}
                    if(importedHas) {
                        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT 1 FROM "+table+" WHERE id=?",new String[]{str(id)})) {
                            if(!c.moveToFirst())throw new IdentityArchiveImport.PrivateHistoryConflict("Local history owner cannot be verified");
                        }
                    }
                } else if(owner.startsWith("session/")) {
                    String target=null;
                    try(Cursor c=incoming.rawQuery("SELECT owner FROM private_session_links WHERE session=?",new String[]{owner})) {
                        if(c.moveToFirst())target=c.getString(0);
                    }
                    if(target!=null) {
                        if(!same)throw new IdentityArchiveImport.PrivateHistoryConflict("Local session exists in imported archive");
                        String previous=privateSessionTarget(owner);
                        if(previous==null||!previous.equals(target))
                            throw new IdentityArchiveImport.PrivateHistoryConflict("Local session identity cannot be verified");
                    }
                }
            }
            if(!same)return;
            // Only the staged copy is changed before attaching the live archive.
            incoming.execSQL("ATTACH DATABASE ? AS previous",new Object[]{file.getPath()});
            try {
                incoming.beginTransaction();
                try {
                    String identities="SELECT 1 FROM main.identities i JOIN previous.identities p ON p.id=i.id"
                            +" WHERE i.network<>p.network OR i.first_seen<>p.first_seen OR NOT EXISTS("
                            +"SELECT 1 FROM main.identity_aliases a JOIN main.technical_masks m ON m.id=a.mask_id"
                            +" JOIN main.atoms nk ON nk.id=a.nick_key JOIN main.atoms ik ON ik.id=m.ident"
                            +" JOIN main.atoms hk ON hk.id=m.host JOIN main.atoms ak ON ak.id=a.account_key"
                            +" JOIN previous.identity_aliases b ON b.identity_id=p.id"
                            +" JOIN previous.technical_masks n ON n.id=b.mask_id"
                            +" JOIN previous.atoms nk2 ON nk2.id=b.nick_key JOIN previous.atoms ik2 ON ik2.id=n.ident"
                            +" JOIN previous.atoms hk2 ON hk2.id=n.host JOIN previous.atoms ak2 ON ak2.id=b.account_key"
                            +" WHERE a.identity_id=i.id AND m.mapping=n.mapping AND nk.value=nk2.value"
                            +" AND ik.value=ik2.value AND hk.value=hk2.value AND ak.value=ak2.value) LIMIT 1";
                    try(Cursor c=incoming.rawQuery(identities,null)) {
                        if(c.moveToFirst())throw new java.io.IOException("Conflicting identity IDs in archive");
                    }
                    String accounts="SELECT 1 FROM (SELECT id,network,mapping,account FROM main.account_anchors"
                            +" UNION ALL SELECT id,network,mapping,account FROM main.archived_account_anchors) i"
                            +" JOIN (SELECT id,network,mapping,account FROM previous.account_anchors"
                            +" UNION ALL SELECT id,network,mapping,account FROM previous.archived_account_anchors) p ON p.id=i.id"
                            +" JOIN main.atoms a ON a.id=i.account JOIN previous.atoms b ON b.id=p.account"
                            +" WHERE i.network<>p.network OR i.mapping<>p.mapping OR a.value<>b.value LIMIT 1";
                    try(Cursor c=incoming.rawQuery(accounts,null)) {
                        if(c.moveToFirst())throw new java.io.IOException("Conflicting account IDs in archive");
                    }
                    try(Cursor c=incoming.rawQuery("SELECT name,seq FROM previous.sqlite_sequence"
                            +" WHERE name IN ('identities','account_anchors')",null)) {
                        while(c.moveToNext()) {
                            String name=c.getString(0);long seq=c.getLong(1);
                            incoming.execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name=?",new Object[]{seq,name});
                            incoming.execSQL("INSERT INTO sqlite_sequence(name,seq) SELECT ?,?"
                                    +" WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name=?)",new Object[]{name,seq,name});
                        }
                    }
                    for(Object[] high:new Object[][]{{"identities",nodeHigh},{"account_anchors",accountHigh}}) {
                        incoming.execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name=?",new Object[]{high[1],high[0]});
                        incoming.execSQL("INSERT INTO sqlite_sequence(name,seq) SELECT ?,?"
                                +" WHERE NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name=?)",new Object[]{high[0],high[1],high[0]});
                    }
                    incoming.setTransactionSuccessful();
                } finally {incoming.endTransaction();}
            } finally {incoming.execSQL("DETACH DATABASE previous");}
        } catch(android.database.SQLException error) {
            throw new java.io.IOException("Cannot reconcile archive identifiers",error);
        }
    }

    /** Worker-only, aggregate diagnostics: includes transient SQLite sidecars. */
    long diskBytes() {
        return SQLiteCompactionPolicy.diskBytes(file);
    }

    /** Worker-only diagnostic; does not initialize or open the archive. */
    public static long diskBytes(Context context) {
        return SQLiteCompactionPolicy.diskBytes(
                new File(context.getApplicationContext().getNoBackupFilesDir(),FILE_NAME));
    }

    public synchronized void close() {
        store.close();
        quotaPinInventoryReady = false;
        archiveInstance = null;
        committedAtoms.clear();committedMasks.clear();
        liveScopes.clear();
        clearCache();
        clearComponents();
        lastPrune = 0;
    }

    /** Clear the derived archive, not chat history or Lua state. */
    public synchronized boolean clear() {
        invalidatePending();
        close();
        SQLiteDatabase.deleteDatabase(file);
        boolean removed = !file.exists() && !new File(file.getPath()+"-wal").exists()
                && !new File(file.getPath()+"-shm").exists() && !new File(file.getPath()+"-journal").exists();
        if (!removed) Log.w("IdentityArchive","Archive deletion failed");
        return removed;
    }

    private static void createAliasTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE identity_aliases(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                +"nick INTEGER NOT NULL REFERENCES atoms(id),mask_id INTEGER NOT NULL REFERENCES technical_masks(id),"
                +"nick_key INTEGER NOT NULL REFERENCES atoms(id),account_key INTEGER NOT NULL REFERENCES atoms(id),"
                +"first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                +"PRIMARY KEY(identity_id,mask_id,nick_key)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX identity_alias_expiry ON identity_aliases(last_seen)");
        db.execSQL("CREATE INDEX identity_alias_lookup ON identity_aliases(mask_id,nick_key,account_key,last_seen)");
    }

    /** Caller owns a transaction; shared by the live database and validated imports. */
    static void migrateAliasHistory(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE identity_aliases RENAME TO identity_aliases_v22");
        db.execSQL("DROP INDEX IF EXISTS identity_alias_expiry");
        db.execSQL("DROP INDEX IF EXISTS identity_alias_lookup");
        createAliasTable(db);
        db.execSQL("INSERT INTO identity_aliases(identity_id,nick,mask_id,nick_key,account_key,first_seen,last_seen)"
                +" SELECT identity_id,nick,mask_id,nick_key,account_key,first_seen,last_seen FROM identity_aliases_v22");
        db.execSQL("DROP TABLE identity_aliases_v22");
        createArchivedAccounts(db);
    }

    private static void createArchivedAccounts(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS archived_account_anchors(id INTEGER PRIMARY KEY,"
                +"network TEXT NOT NULL,mapping INTEGER NOT NULL CHECK(mapping BETWEEN 1 AND 3),"
                +"account INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS archived_account_expiry ON archived_account_anchors(last_seen)");
        db.execSQL("CREATE INDEX IF NOT EXISTS archived_account_lookup ON archived_account_anchors(network,mapping,account)");
    }

    private static final class Store extends SQLiteOpenHelper {
        Store(Context context, String path) { super(context,path,null,SCHEMA_VERSION); }
        @Override public void onConfigure(SQLiteDatabase db) {
            db.setForeignKeyConstraintsEnabled(true);
        }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE atoms(id INTEGER PRIMARY KEY,value TEXT NOT NULL UNIQUE)");
            createAccountAnchors(db);
            createMetadata(db);
            createTechnicalTables(db);
            createPrivatePins(db);
            createAccountPins(db);
            createSessionLinks(db);
            createUnassigned(db);
            createParameterBlocks(db);
        }

        private void createParameterBlocks(SQLiteDatabase db){
            db.execSQL("CREATE TABLE IF NOT EXISTS parameter_blocks(identity_id INTEGER REFERENCES identities(id) ON DELETE CASCADE,"
                    +"field INTEGER,atom INTEGER REFERENCES atoms(id),PRIMARY KEY(identity_id,field,atom)) WITHOUT ROWID");
            String cols="identity_id,kind,p1,p2,p3,last_seen,";
            db.execSQL("CREATE VIEW IF NOT EXISTS key_parameters AS SELECT "+cols
                    +"CASE WHEN kind=1 THEN 3 WHEN kind=7 THEN 2 WHEN kind<7 THEN 0 ELSE 1 END field,"
                    +"CASE WHEN kind<7 THEN p2 ELSE p1 END atom FROM recognition_keys UNION ALL SELECT "+cols
                    +"CASE WHEN kind IN(3,7) THEN 1 WHEN kind IN(4,8) THEN 4 WHEN kind IN(5,9) THEN 5 ELSE 6 END,"
                    +"CASE WHEN kind<7 THEN p3 ELSE p2 END FROM recognition_keys WHERE kind<>1");
        }
        private void createUnassigned(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS unassigned_observations(mask_id INTEGER NOT NULL REFERENCES technical_masks(id),"
                    +"nick TEXT NOT NULL,account TEXT NOT NULL,first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    +"PRIMARY KEY(mask_id,nick,account)) WITHOUT ROWID");
        }
        private void createSessionLinks(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS private_session_links(server TEXT NOT NULL,session TEXT PRIMARY KEY,owner TEXT NOT NULL) WITHOUT ROWID");
            db.execSQL("CREATE INDEX IF NOT EXISTS private_session_links_owner ON private_session_links(owner)");
            db.execSQL("CREATE INDEX IF NOT EXISTS private_session_links_server ON private_session_links(server)");
        }
        private void createAccountPins(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS private_account_pins(server TEXT NOT NULL,account_id INTEGER NOT NULL REFERENCES account_anchors(id) ON DELETE CASCADE,PRIMARY KEY(server,account_id)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX IF NOT EXISTS private_account_pins_account ON private_account_pins(account_id)");
            db.execSQL("CREATE INDEX IF NOT EXISTS account_anchor_expiry ON account_anchors(last_seen)");
        }
        private void createPrivatePins(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE private_history_pins(server TEXT NOT NULL,identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,PRIMARY KEY(server,identity_id)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX private_history_pins_identity ON private_history_pins(identity_id)");
        }
        private void createTechnicalTables(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE identities(id INTEGER PRIMARY KEY AUTOINCREMENT,network TEXT NOT NULL,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX identities_network ON identities(network)");
            db.execSQL("CREATE TABLE observed_nodes(identity_id INTEGER PRIMARY KEY REFERENCES identities(id) ON DELETE CASCADE,"
                    + "mapping INTEGER NOT NULL,nick INTEGER NOT NULL REFERENCES atoms(id),"
                    + "ident INTEGER NOT NULL REFERENCES atoms(id),host INTEGER NOT NULL REFERENCES atoms(id),"
                    + "account INTEGER NOT NULL REFERENCES atoms(id),account_key INTEGER NOT NULL REFERENCES atoms(id),last_seen INTEGER NOT NULL)");
            createAliasTables(db);
            db.execSQL("CREATE TABLE recognition_keys(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "kind INTEGER NOT NULL,p1 INTEGER NOT NULL REFERENCES atoms(id),p2 INTEGER NOT NULL REFERENCES atoms(id),"
                    + "p3 INTEGER NOT NULL REFERENCES atoms(id),blocked INTEGER NOT NULL DEFAULT 0,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "PRIMARY KEY(identity_id,kind,p1,p2,p3)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX recognition_lookup ON recognition_keys(kind,p1,p2,p3)");
            db.execSQL("CREATE INDEX recognition_key_expiry ON recognition_keys(last_seen)");
            createIdentityRealNames(db);
            db.execSQL("CREATE TABLE identity_links(left_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "right_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,kind TEXT NOT NULL,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,blocked INTEGER NOT NULL DEFAULT 0,"
                    + "CHECK(left_id<right_id),PRIMARY KEY(left_id,right_id,kind)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX identity_links_right ON identity_links(right_id)");
            db.execSQL("CREATE INDEX identity_links_expiry ON identity_links(last_seen)");
        }
        private void createIdentityRealNames(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS identity_real_names(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    +"real_name INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    +"PRIMARY KEY(identity_id,real_name)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX IF NOT EXISTS identity_real_name_expiry ON identity_real_names(last_seen)");
        }

        private void createAliasTables(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE technical_masks(id INTEGER PRIMARY KEY,network INTEGER NOT NULL REFERENCES atoms(id),"
                    + "mapping INTEGER NOT NULL,ident INTEGER NOT NULL REFERENCES atoms(id),host INTEGER NOT NULL REFERENCES atoms(id),"
                    + "UNIQUE(network,mapping,ident,host))");
            createAliasTable(db);
        }
        private void createEventTable(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE identity_session_events(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "at INTEGER NOT NULL,kind TEXT NOT NULL,before_nick INTEGER NOT NULL REFERENCES atoms(id),"
                    + "after_nick INTEGER NOT NULL REFERENCES atoms(id),account INTEGER NOT NULL REFERENCES atoms(id),"
                    + "PRIMARY KEY(identity_id,at,kind,before_nick,after_nick,account)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX identity_session_events_expiry ON identity_session_events(at)");
        }
        private String columnType(SQLiteDatabase db,String table,String name) {
            try(Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)) {
                while(c.moveToNext())if(name.equals(c.getString(1)))return c.getString(2);
            }
            return "";
        }

        /** Transactional upgrade: preserve exact masks, owners and transition dates. */
        private void normalizeMasks(SQLiteDatabase db) {
            if(!columnType(db,"identity_aliases","mask_key").isEmpty()) {
                db.execSQL("ALTER TABLE identity_aliases RENAME TO identity_aliases_v17");
                db.execSQL("DROP INDEX IF EXISTS identity_alias_expiry");
                createAliasTables(db);
                Map<String,Long> batch=new HashMap<>();
                try(Cursor c=db.rawQuery("SELECT identity_id,nick,mask_key,account_key,first_seen,last_seen FROM identity_aliases_v17",null)) {
                    int count=0;
                    while(c.moveToNext()) {
                        String[] p=unpack(c.getString(2),5);
                        MaskRef mask=maskRef(db,batch,p[0],mappingCode(IRCCaseMapping.valueOf(p[1])),
                                p[2],p[3],p[4]);
                        db.execSQL("INSERT INTO identity_aliases(identity_id,nick,mask_id,nick_key,account_key,first_seen,last_seen)"
                                + " VALUES(?,?,?,?,?,?,?)",new Object[]{c.getLong(0),c.getLong(1),mask.id,mask.nick,c.getLong(3),
                                c.getLong(4),c.getLong(5)});
                        if(++count%BATCH_LIMIT==0)batch.clear();
                    }
                }
                db.execSQL("DROP TABLE identity_aliases_v17");
            }
            if("TEXT".equalsIgnoreCase(columnType(db,"identity_session_events","before_nick"))) {
                db.execSQL("ALTER TABLE identity_session_events RENAME TO identity_session_events_v17");
                db.execSQL("DROP INDEX IF EXISTS identity_session_events_expiry");
                createEventTable(db);
                Map<String,Long> batch=new HashMap<>();
                try(Cursor c=db.rawQuery("SELECT identity_id,at,kind,before_nick,after_nick,account FROM identity_session_events_v17",null)) {
                    int count=0;
                    while(c.moveToNext()) {
                        db.execSQL("INSERT INTO identity_session_events(identity_id,at,kind,before_nick,after_nick,account)"
                                + " VALUES(?,?,?,?,?,?)",new Object[]{c.getLong(0),c.getLong(1),c.getString(2),
                                atom(db,batch,c.getString(3)),atom(db,batch,c.getString(4)),atom(db,batch,c.getString(5))});
                        if(++count%BATCH_LIMIT==0)batch.clear();
                    }
                }
                db.execSQL("DROP TABLE identity_session_events_v17");
            }
        }
        private void createMetadata(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS identity_metadata(id INTEGER PRIMARY KEY CHECK(id=1),instance TEXT NOT NULL,account_pins_ready INTEGER NOT NULL DEFAULT 1)");
            db.execSQL("INSERT OR IGNORE INTO identity_metadata(id,instance) VALUES(1,?)",
                    new Object[]{java.util.UUID.randomUUID().toString()});
        }
        private void createAccountAnchors(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE account_anchors(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "network TEXT NOT NULL,mapping INTEGER NOT NULL CHECK(mapping BETWEEN 1 AND 3),"
                    + "account INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "UNIQUE(network,mapping,account))");
            createArchivedAccounts(db);
        }

        @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
            if(newVersion!=SCHEMA_VERSION||oldVersion<1||oldVersion>=SCHEMA_VERSION)
                throw new IllegalStateException("Unsupported identity archive schema");
            db.execSQL("DROP VIEW IF EXISTS key_parameters");
            if(oldVersion<18){
                db.execSQL("DROP TABLE IF EXISTS unassigned_observations");
                upgradeLegacy(db,oldVersion);
            }
            if(oldVersion>=18&&oldVersion<23)migrateAliasHistory(db);
            createArchivedAccounts(db);
            createUnassigned(db);
            createIdentityRealNames(db);
            // Old IP2 is exactly the new IP1 for long cloaks.
            String suffix=" AND CASE WHEN kind<7 THEN p3 ELSE p2 END IN(SELECT id FROM atoms WHERE value GLOB '1:[6-9]*' OR value GLOB '2:*')";
            if(oldVersion<20){
                db.delete("recognition_keys","kind IN(5,9)"+suffix,null);
                db.execSQL("UPDATE recognition_keys SET kind=kind-1 WHERE kind IN(6,10)"+suffix);
            }
            createParameterBlocks(db);
            db.execSQL("DROP TABLE IF EXISTS identity_session_events");
        }
        private void upgradeLegacy(SQLiteDatabase db,int oldVersion) {
            createSessionLinks(db);
            if(oldVersion>=16){normalizeMasks(db);return;}
            // Remove obsolete Candidate structures only; preserve live graph, account IDs, namespace and PVT refs.
            db.execSQL("DROP TABLE IF EXISTS private_query_accounts");
            if(oldVersion>=11){
                db.execSQL("DROP TABLE IF EXISTS masks");
                db.execSQL("DROP TABLE IF EXISTS accounts");
                db.execSQL("DELETE FROM identities WHERE id NOT IN(SELECT identity_id FROM observed_nodes)");
                if(oldVersion<13)createPrivatePins(db);
                // Legacy mapping=0 never authorized current account-owned PVTs.
                db.delete("account_anchors","mapping=0",null);
                createAccountPins(db);
                boolean hasReady=false;
                try(Cursor c=db.rawQuery("PRAGMA table_info(identity_metadata)",null)) {
                    while(c.moveToNext())if("account_pins_ready".equals(c.getString(1)))hasReady=true;
                }
                if(!hasReady)db.execSQL("ALTER TABLE identity_metadata ADD COLUMN account_pins_ready INTEGER NOT NULL DEFAULT 0");
                db.execSQL("UPDATE identity_metadata SET account_pins_ready=0 WHERE id=1");
                normalizeMasks(db);
                return;
            }
            // Older Candidate schemas used incompatible technical observations.
            db.execSQL("DROP TABLE IF EXISTS private_history_pins");
            for(String table:new String[]{"identity_sessions","identity_session_events","identity_aliases",
                    "technical_masks","identity_links","recognition_keys","recognition_dates","observed_nodes","masks","accounts","identities"})
                db.execSQL("DROP TABLE IF EXISTS "+table);
            db.execSQL("DROP TABLE IF EXISTS identity_metadata");
            if(oldVersion<5) {
                db.execSQL("DROP TABLE IF EXISTS account_anchors");
                db.execSQL("DROP TABLE IF EXISTS atoms");
                onCreate(db);
            } else {
                db.delete("account_anchors","mapping=0",null);
                db.execSQL("DELETE FROM atoms WHERE id NOT IN(SELECT account FROM account_anchors)");
                createMetadata(db);
                createTechnicalTables(db);
                createPrivatePins(db);
                createAccountPins(db);
                db.execSQL("UPDATE identity_metadata SET account_pins_ready=0 WHERE id=1");
            }
        }
    }
}
