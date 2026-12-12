package io.mrarm.irc.identity;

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

/**
 * Local storage foundation, not a recognizer. The caller assigns observations to an ID.
 * No IRC traffic, no message text, no guesses about accounts, cloaks or network names.
 * All disk methods must be called on a worker; serialized here to keep transactions and
 * the bounded read cache coherent. IDs belong to this archive, not to the IRC protocol.
 */
public final class IdentityArchive {
    public static final int CACHE_IDENTITIES = 4096;
    static final int CACHE_BYTES = 2 * 1024 * 1024; // conservative estimated payload budget
    static final int SNAPSHOT_LIMIT = 128;
    static final int BATCH_LIMIT = 512;
    private static final long DAY_MS = 86_400_000L;
    private static final String FILE_NAME = "irc-identities.db";
    private static IdentityArchive instance;

    private final Context context;
    private final File file;
    private final Store store;
    private final LinkedHashMap<Long, Snapshot> cache = new LinkedHashMap<>(16, .75f, true);
    private int cacheBytes;
    private long lastPrune;
    private static final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong();
    public static long generation() { return generation.get(); }
    public static void invalidatePending() { generation.incrementAndGet(); }
    private static final java.util.concurrent.atomic.AtomicLong moderationRevision = new java.util.concurrent.atomic.AtomicLong();
    public static long moderationRevision() { return moderationRevision.get(); }
    static void invalidateModerationEvidence() { moderationRevision.incrementAndGet(); }
    private String archiveInstance;

    /** Durable namespace for node references stored outside this database.
     * A deleted/recreated archive must never reuse the previous namespace. */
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
        // Keep the helper and preferences tied to the same application context.
        // In particular, a recreated test application must not reuse the previous
        // application's singleton (including its closed database and preferences).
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

    public static final class Observation {
        public final long identityId, seenAt;
        public final String nick, ident, host, account;
        public Observation(long identityId, String nick, String ident, String host,
                           String account, long seenAt) {
            if (identityId <= 0 || seenAt <= 0) throw new IllegalArgumentException("Invalid observation");
            this.identityId = identityId;
            this.seenAt = seenAt;
            this.nick = value(nick, 64, true);
            this.ident = value(ident, 64, false);
            this.host = value(host, 192, false);
            // Empty means unknown; * means explicit logout. Do not equate either to an account.
            this.account = "0".equals(account) ? "*" : value(account, 64, false);
        }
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
        /** Raw observations only. Larger identities must be read with readMasks(). */
        public final List<Mask> masks;
        public final boolean complete;
        Snapshot(long id, String network, long firstSeen, long lastSeen, List<Mask> masks) {
            this.id = id; this.network = network; this.firstSeen = firstSeen; this.lastSeen = lastSeen;
            complete = masks.size() <= SNAPSHOT_LIMIT;
            this.masks = Collections.unmodifiableList(new ArrayList<>(
                    masks.subList(0, Math.min(masks.size(), SNAPSHOT_LIMIT))));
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

    /** Caller supplies a trusted, network-scoped key, not the user's display name. */
    public synchronized long createIdentity(String network, long seenAt) {
        if (!IdentityArchiveSettings.isEnabled(context)) return 0;
        network = value(network, 256, true);
        if (seenAt <= 0) throw new IllegalArgumentException("Invalid timestamp");
        ContentValues row = new ContentValues();
        row.put("network", network);
        row.put("first_seen", seenAt);
        row.put("last_seen", seenAt);
        return store.getWritableDatabase().insertOrThrow("identities", null, row);
    }

    /**
     * One transaction for a bounded batch. Exact observed tuples are deduplicated.
     * Raw case is preserved; IRC case mapping and matching belong to the next phase.
     * No inference or union is performed. Different IDs may share the same tuple/account.
     */
    public synchronized boolean recordBatch(List<Observation> observations) {
        if (!IdentityArchiveSettings.isEnabled(context)) return false;
        if (observations.size() > BATCH_LIMIT) throw new IllegalArgumentException("Batch too large");
        if (observations.isEmpty()) return true;
        SQLiteDatabase db = store.getWritableDatabase();
        Map<String, Long> atoms = new HashMap<>();
        db.beginTransaction();
        try {
            for (Observation o : observations) {
                writeObservation(db, atoms, o);
                // The raw phase-1 API has no trusted CASEMAPPING. Keep its exact
                // account spelling in a separate legacy scope, never infer a fold.
                if (IdentityRecognition.authenticated(o.account)) {
                    String network;
                    try (Cursor c=db.rawQuery("SELECT network FROM identities WHERE id=?",
                            new String[]{str(o.identityId)})) {
                        if(!c.moveToFirst())throw new IllegalStateException("Missing identity");
                        network=c.getString(0);
                    }
                    rememberAccount(db,network,0,atom(db,atoms,o.account),o.seenAt,o.seenAt);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        for (Observation o : observations) invalidate(o.identityId);
        maintain(System.currentTimeMillis(), false);
        return true;
    }

    private void writeObservation(SQLiteDatabase db, Map<String, Long> atoms, Observation o) {
        long n = atom(db, atoms, o.nick), i = atom(db, atoms, o.ident);
        long h = atom(db, atoms, o.host), a = atom(db, atoms, o.account);
        // Foreign keys reject an unknown identity, rolling back the whole batch.
        db.execSQL("INSERT OR IGNORE INTO masks(identity_id,nick,ident,host,account,first_seen,last_seen)"
                + " VALUES(?,?,?,?,?,?,?)", new Object[]{o.identityId,n,i,h,a,o.seenAt,o.seenAt});
        db.execSQL("UPDATE masks SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                + " WHERE identity_id=? AND nick=? AND ident=? AND host=? AND account=?",
                new Object[]{o.seenAt,o.seenAt,o.identityId,n,i,h,a});
        db.execSQL("UPDATE identities SET first_seen=min(first_seen,?),last_seen=max(last_seen,?) WHERE id=?",
                new Object[]{o.seenAt,o.seenAt,o.identityId});
        if (!o.account.isEmpty() && !"*".equals(o.account)) {
            db.execSQL("INSERT OR IGNORE INTO accounts(identity_id,account,first_seen,last_seen)"
                    + " VALUES(?,?,?,?)", new Object[]{o.identityId,a,o.seenAt,o.seenAt});
            db.execSQL("UPDATE accounts SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    + " WHERE identity_id=? AND account=?",
                    new Object[]{o.seenAt,o.seenAt,o.identityId,a});
        }
    }

    /**
     * A raw tuple node is NOT a resolved person. Its recognition keys and explicit
     * session transitions form reversible candidate edges. No identity IDs are merged.
     * The whole bounded batch, including both sides of a NICK, is atomic.
     */
    public synchronized boolean recordRecognitionBatch(List<IdentityRecognition.Event> events, long expectedGeneration) {
        if (expectedGeneration != generation() || !IdentityArchiveSettings.isEnabled(context)) return false;
        if (events.size() > BATCH_LIMIT) throw new IllegalArgumentException("Batch too large");
        if (events.isEmpty()) return true;
        SQLiteDatabase db = store.getWritableDatabase();
        Map<String, Long> atoms = new HashMap<>();
        java.util.Set<Long> changed = new java.util.HashSet<>();
        db.beginTransaction();
        try {
            for (IdentityRecognition.Event event : events) {
                if (event.before == null) continue;
                if (!event.before.valid()) {
                    IdentityRecognition.Sample s = event.before;
                    if (s.accountObservation())
                        rememberAccount(db,s.network,mappingCode(s.mapping),
                                atom(db,atoms,IdentityRecognition.fold(s.account,s.mapping)),s.at,s.at);
                    continue;
                }
                long from = recordSample(db, atoms, event.before);
                changed.add(from);
                if (event.after != null && event.after.valid()) {
                    long to = recordSample(db, atoms, event.after);
                    changed.add(to);
                    if (from == to) {
                        // Only actual server events have a transition here.
                        db.execSQL("INSERT OR IGNORE INTO identity_session_events(identity_id,at,kind,before_nick,after_nick,account)"
                                + " VALUES(?,?,?,?,?,?)",new Object[]{from,event.before.at,event.transition.name(),
                                event.before.nick,event.after.nick,event.after.account});
                    } else {
                        Object[] args = {Math.min(from,to),Math.max(from,to),event.transition.name(),
                                event.before.at,event.before.at};
                        db.execSQL("INSERT OR IGNORE INTO identity_links(left_id,right_id,kind,first_seen,last_seen)"
                                + " VALUES(?,?,?,?,?)",args);
                        db.execSQL("UPDATE identity_links SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                                + " WHERE left_id=? AND right_id=? AND kind=?",
                                new Object[]{event.before.at,event.before.at,args[0],args[1],args[2]});
                    }
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        for (Long id : changed) invalidate(id);
        maintain(System.currentTimeMillis(), false);
        return true;
    }

    private long recordSample(SQLiteDatabase db, Map<String, Long> atoms, IdentityRecognition.Sample s) {
        long[] tuple = tupleRefs(db,atoms,s);
        long cutoff = s.at - IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        long id = sessionNode(db,s,cutoff,false);
        if(id==0) {
            // A transport token is not an identity. A new session may reuse
            // the same distinctive exact mask, without inheriting an account.
            id=lookupNode(db,tuple,s.network,cutoff);
            if(id==0&&IdentityRecognition.authenticated(s.account))
                id=lookupAuthenticatedMask(db,tuple,s.network,cutoff);
            if(id==0&&!s.sessionScope.isEmpty()&&!IdentityRecognition.authenticated(s.account)
                    &&IdentityRecognition.keys(s).stream().anyMatch(k->k.kind==IdentityRecognition.Kind.HOST_IDENT))
                id=lookupAnonymousMask(db,tuple,s.network,cutoff);
        }
        if(id==0) {
            ContentValues row=new ContentValues();
            row.put("network",s.network); row.put("first_seen",s.at); row.put("last_seen",s.at);
            id=db.insertOrThrow("identities",null,row);
            db.execSQL("INSERT INTO observed_nodes(identity_id,mapping,nick,ident,host,account,scope,last_seen)"
                    + " VALUES(?,?,?,?,?,?,?,?)",
                    new Object[]{id,tuple[0],tuple[1],tuple[2],tuple[3],tuple[4],tuple[5],s.at});
        } else {
            // Canonical tuple tracks the latest actual observation.
            db.execSQL("UPDATE observed_nodes SET mapping=?,nick=?,ident=?,host=?,account=?,scope=?,last_seen=?"
                    + " WHERE identity_id=? AND last_seen<=?",
                    new Object[]{tuple[0],tuple[1],tuple[2],tuple[3],tuple[4],tuple[5],s.at,id,s.at});
        }
        if(!s.sessionScope.isEmpty()) {
            String account=IdentityRecognition.authenticated(s.account)?
                    IdentityRecognition.fold(s.account,s.mapping):"";
            db.execSQL("INSERT OR IGNORE INTO identity_sessions(scope,identity_id,mapping,ident,host,account,last_seen)"
                    + " VALUES(?,?,?,?,?,?,?)",new Object[]{s.sessionScope,id,tuple[0],s.ident,s.host,account,s.at});
            if(sessionNode(db,s,cutoff,false)!=id)
                throw new IllegalStateException("Conflicting live identity segment");
            db.execSQL("UPDATE identity_sessions SET last_seen=max(last_seen,?),"
                    + " account=CASE WHEN account='' THEN ? ELSE account END WHERE scope=?",
                    new Object[]{s.at,account,s.sessionScope});
        }
        writeObservation(db,atoms,new Observation(id,s.nick,s.ident,s.host,s.account,s.at));
        if(!s.sessionScope.isEmpty()) {
            db.execSQL("INSERT OR IGNORE INTO identity_aliases(identity_id,nick,first_seen,last_seen)"
                    + " VALUES(?,?,?,?)",new Object[]{id,tuple[1],s.at,s.at});
            db.execSQL("UPDATE identity_aliases SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    + " WHERE identity_id=? AND nick=?",new Object[]{s.at,s.at,id,tuple[1]});
            // Only the canonical technical mask is retained. The observed_nodes
            // timestamp protects it against an older queued observation.
            compactSessionMasks(db,id);
        }
        // All keys of an exact tuple are generated and observed together.
        // Date sharing is local to this node, never to its correlated component.
        List<IdentityRecognition.Key> keys=IdentityRecognition.keys(s);
        if(!keys.isEmpty()) {
            db.execSQL("INSERT OR IGNORE INTO recognition_dates(identity_id,first_seen,last_seen) VALUES(?,?,?)",
                    new Object[]{id,s.at,s.at});
            db.execSQL("UPDATE recognition_dates SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    + " WHERE identity_id=?",new Object[]{s.at,s.at,id});
        }
        for(IdentityRecognition.Key key:keys) {
            long[] k=keyRefs(db,atoms,key.kind,key.value);
            if(key.kind==IdentityRecognition.Kind.ACCOUNT)
                rememberAccount(db,s.network,mappingCode(s.mapping),k[2],s.at,s.at);
            db.execSQL("INSERT OR IGNORE INTO recognition_keys(identity_id,kind,p1,p2,p3,first_seen,last_seen)"
                    + " VALUES(?,?,?,?,?,?,?)",new Object[]{id,k[0],k[1],k[2],k[3],s.at,s.at});
            db.execSQL("UPDATE recognition_keys SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    + " WHERE identity_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                    new Object[]{s.at,s.at,id,k[0],k[1],k[2],k[3]});
        }
        return id;
    }

    public static final class Evidence {
        public final long from, to, lastSeen;
        public final String kind, key;
        Evidence(long from, long to, String kind, String key, long lastSeen) {
            this.from=from;this.to=to;this.kind=kind;this.key=key;this.lastSeen=lastSeen;
        }
    }

    /**
     * Permanent record of a server-observed account, not a person's identity
     * or a graph node. This ID has its own namespace and survives mask expiry.
     */
    public static final class AccountAnchor {
        public final long id, firstSeen, lastSeen;
        public final String network, account;
        /** Null only for legacy exact-case records with unknown CASEMAPPING. */
        public final io.mrarm.chatlib.irc.IRCCaseMapping mapping;
        AccountAnchor(Cursor c) {
            id=c.getLong(0);network=c.getString(1);
            int code=c.getInt(2);
            mapping=code==0?null:mappingFromCode(code);
            account=c.getString(3);firstSeen=c.getLong(4);lastSeen=c.getLong(5);
        }
    }

    public static final class Candidates {
        public final List<Long> ids;
        public final List<Evidence> evidence;
        public final boolean complete;
        /** Separate account observation, never an extra candidate or authorization
         * to bypass a suppressed edge. Related() returns only the live graph. */
        public final AccountAnchor accountAnchor;
        Candidates(java.util.Set<Long> ids, List<Evidence> evidence, boolean complete) {
            this(ids,evidence,complete,null);
        }
        Candidates(java.util.Set<Long> ids, List<Evidence> evidence, boolean complete, AccountAnchor accountAnchor) {
            this.ids=Collections.unmodifiableList(new ArrayList<>(ids));
            this.evidence=Collections.unmodifiableList(evidence);
            this.complete=complete;
            this.accountAnchor=accountAnchor;
        }
        public boolean ambiguous() { return !complete || ids.size()>1; }
    }

    /** Exact raw observation anchor, not a recognized identity. Worker-only. */
    public synchronized long findObservationNode(IdentityRecognition.Sample sample) {
        if(!sample.valid()||!file.exists())return 0;
        long cutoff=sample.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        SQLiteDatabase db=store.getReadableDatabase();
        if(!sample.sessionScope.isEmpty())return sessionNode(db,sample,cutoff,true);
        long[] tuple=tupleRefs(db,null,sample);
        long id=lookupNode(db,tuple,sample.network,cutoff);
        return id==0&&IdentityRecognition.authenticated(sample.account)?
                lookupAuthenticatedMask(db,tuple,sample.network,cutoff):id;
    }

    /** Direct candidates only; never choose one silently. Lookup is worker-only. */
    public synchronized Candidates findCandidates(IdentityRecognition.Sample sample, int limit) {
        checkLimit(limit);
        java.util.Set<Long> ids=new java.util.LinkedHashSet<>();
        List<Evidence> edges=new ArrayList<>();
        if(!sample.valid() || !file.exists()) return new Candidates(ids,edges,true);
        SQLiteDatabase db=store.getReadableDatabase();
        long cutoff=sample.at-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        boolean complete=true;
        for(IdentityRecognition.Key k:IdentityRecognition.keys(sample)) {
            long[] refs=keyRefs(db,null,k.kind,k.value);
            if(refs[1]==0||refs[2]==0||refs[3]==0)continue;
            try(Cursor c=db.rawQuery("SELECT k.identity_id,k.last_seen FROM recognition_keys k"
                    + " JOIN identities t ON t.id=k.identity_id"
                    + " WHERE t.network=? AND k.kind=? AND k.p1=? AND k.p2=? AND k.p3=? AND k.blocked=0"
                    + " AND k.last_seen>=? ORDER BY k.identity_id LIMIT ?",
                    new String[]{sample.network,str(refs[0]),str(refs[1]),str(refs[2]),str(refs[3]),
                            str(cutoff),str(limit+1)})) {
                int n=0;
                while(c.moveToNext()) {
                    if(++n>limit || (ids.size()>=limit&&!ids.contains(c.getLong(0)))) {complete=false;break;}
                    ids.add(c.getLong(0));edges.add(new Evidence(0,c.getLong(0),k.kind.name(),k.value,c.getLong(1)));
                }
            }
        }
        return new Candidates(ids,edges,complete,lookupAccountAnchor(db,sample.network,sample.mapping,sample.account));
    }

    /**
     * Bounded graph walk, recomputed from current evidence. Expiration or suppressing
     * an edge can split the component; no union-find or destructive history merge.
     * Evidence is representative (one star per shared key), not every possible pair.
     * A truncated result must never be treated as a definitive identity.
     */
    public synchronized Candidates related(long id,long now,int limit) {
        checkLimit(limit);
        java.util.Set<Long> seen=new java.util.LinkedHashSet<>();
        List<Evidence> edges=new ArrayList<>();
        if(!file.exists()) return new Candidates(seen,edges,true);
        SQLiteDatabase db=store.getReadableDatabase();
        try(Cursor c=db.rawQuery("SELECT id FROM identities WHERE id=?",new String[]{Long.toString(id)})) {
            if(!c.moveToFirst()) return new Candidates(seen,edges,true);
        }
        long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        java.util.ArrayDeque<Long> queue=new java.util.ArrayDeque<>();
        seen.add(id);queue.add(id);
        boolean complete=true;
        // A shared key is a hyperedge, not a clique of independently observed
        // pairwise edges. Expand each active key once and return a representative
        // star of evidence. Traversal still considers every active membership.
        int edgeLimit=Math.min(4096,limit*16);
        java.util.Set<String> expandedKeys=new java.util.HashSet<>();
        java.util.Set<String> expandedLinks=new java.util.HashSet<>();
        String network;
        try(Cursor c=db.rawQuery("SELECT network FROM identities WHERE id=?",
                new String[]{Long.toString(id)})) {
            if(!c.moveToFirst()) return new Candidates(seen,edges,true);
            network=c.getString(0);
        }
        while(!queue.isEmpty() && complete) {
            long from=queue.remove();
            String f=Long.toString(from),c=Long.toString(cutoff);
            try(Cursor keys=db.rawQuery("SELECT k.kind,k.p1,k.p2,k.p3,k.last_seen,a.value,b.value,d.value"
                    + " FROM recognition_keys k JOIN atoms a ON a.id=k.p1"
                    + " JOIN atoms b ON b.id=k.p2 JOIN atoms d ON d.id=k.p3"
                    + " WHERE k.identity_id=? AND k.blocked=0"
                    + " AND k.last_seen>=? ORDER BY k.kind,k.p1,k.p2,k.p3",
                    new String[]{f,c})) {
                while(complete && keys.moveToNext()) {
                    String code=keys.getString(0),p1=keys.getString(1),p2=keys.getString(2),p3=keys.getString(3);
                    if(!expandedKeys.add(code+":"+p1+":"+p2+":"+p3)) continue;
                    IdentityRecognition.Kind criterion=kindFromCode(keys.getInt(0));
                    String kind=criterion.name();
                    String value=keyArity(criterion)==2
                            ?IdentityRecognition.pack(keys.getString(5),keys.getString(6))
                            :IdentityRecognition.pack(keys.getString(5),keys.getString(6),keys.getString(7));
                    long lastSeen=keys.getLong(4);
                    try(Cursor members=db.rawQuery("SELECT k.identity_id,k.last_seen FROM recognition_keys k"
                            + " JOIN identities t ON t.id=k.identity_id"
                                    + " WHERE k.kind=? AND k.p1=? AND k.p2=? AND k.p3=? AND k.identity_id<>?"
                            + " AND t.network=? AND k.blocked=0"
                            + " AND k.last_seen>=?"
                            + " ORDER BY k.identity_id LIMIT ?",
                            new String[]{code,p1,p2,p3,f,network,c,Integer.toString(edgeLimit+1)})) {
                        while(members.moveToNext()) {
                            long to=members.getLong(0);
                            if(edges.size()>=edgeLimit || (seen.size()>=limit&&!seen.contains(to))) {
                                complete=false;break;
                            }
                            edges.add(new Evidence(from,to,kind,value,Math.min(lastSeen,members.getLong(1))));
                            if(seen.add(to))queue.add(to);
                        }
                    }
                }
            }
            if(!complete)break;
            try(Cursor links=db.rawQuery("SELECT left_id,right_id,kind,last_seen FROM identity_links"
                    + " WHERE (left_id=? OR right_id=?) AND blocked=0 AND last_seen>=?"
                    + " ORDER BY left_id,right_id,kind",
                    new String[]{f,f,c})) {
                while(links.moveToNext()) {
                    long left=links.getLong(0),right=links.getLong(1);
                    String kind=links.getString(2);
                    if(!expandedLinks.add(left+":"+right+":"+kind))continue;
                    long to=left==from?right:left;
                    if(edges.size()>=edgeLimit || (seen.size()>=limit&&!seen.contains(to))) {
                        complete=false;break;
                    }
                    edges.add(new Evidence(from,to,kind,"",links.getLong(3)));
                    if(seen.add(to))queue.add(to);
                }
            }
        }
        return new Candidates(seen,edges,complete);
    }

    public enum SearchField { NICK, IDENT, HOST, ACCOUNT }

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

    /**
     * Explicit, exact-field discovery; never a recognition rule. Use the existing
     * atom dictionary rather than creating more large indexes for an occasional
     * user-initiated search. All queries run off the UI/IRC threads. The account
     * page is separate from the observed masks and never joins their identities.
     * Each page has an independent limit for observations and account anchors.
     */
    public synchronized SearchPage searchLocal(String network,SearchField field,String query,
                                               long now,int offset,int limit) {
        if(field==null||now<=0||offset<0||limit<1||limit>100)
            throw new IllegalArgumentException("Invalid local identity search");
        query=value(query,field==SearchField.HOST?192:64,true);
        if(network!=null)network=value(network,256,true);
        List<SearchHit> hits=new ArrayList<>();
        List<AccountAnchor> anchors=new ArrayList<>();
        if(!file.exists())return new SearchPage(hits,anchors,false);
        SQLiteDatabase db=store.getReadableDatabase();
        long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        String column;
        switch(field) {
            case NICK:column="n.value";break;
            case IDENT:column="i.value";break;
            case HOST:column="h.value";break;
            case ACCOUNT:column="a.value";break;
            default:throw new IllegalArgumentException("Unknown search field");
        }
        List<String> args=new ArrayList<>();
        args.add(str(cutoff));
        if(network!=null)args.add(network);
        String condition;
        if(field==SearchField.NICK||field==SearchField.ACCOUNT) {
            // CASEMAPPING is taken from each observed tuple, not from the
            // current connection. Legacy raw rows fall back to ASCII discovery.
            condition=foldedSearch(column,"o.mapping",false,args,query);
        } else {
            condition=column+" = ? COLLATE NOCASE";
            args.add(query);
        }
        if(field==SearchField.NICK || field==SearchField.ACCOUNT) {
            String table=field==SearchField.NICK?"identity_aliases":"accounts";
            String key=field==SearchField.NICK?"nick":"account";
            args.add(str(cutoff));
            String aliasCondition=foldedSearch("v.value","o.mapping",false,args,query);
            condition="("+condition+" OR EXISTS(SELECT 1 FROM "+table+" x JOIN atoms v ON v.id=x."+key
                    +" WHERE x.identity_id=m.identity_id AND x.last_seen>=? AND "+aliasCondition+"))";
        }
        args.add(str(limit+1));args.add(str(offset));
        // One result per technical segment; aliases lead to its latest actual
        // mask, not a fabricated combination of a past nick and current account.
        try(Cursor c=db.rawQuery("SELECT n.value,i.value,h.value,a.value,m.first_seen,max(m.last_seen),m.identity_id,t.network"
                + " FROM masks m JOIN identities t ON t.id=m.identity_id"
                + " JOIN atoms n ON n.id=m.nick JOIN atoms i ON i.id=m.ident"
                + " JOIN atoms h ON h.id=m.host JOIN atoms a ON a.id=m.account"
                + " LEFT JOIN observed_nodes o ON o.identity_id=m.identity_id"
                + " WHERE m.last_seen>=?" +(network==null?"":" AND t.network=?")
                + " AND "+condition+" GROUP BY m.identity_id ORDER BY max(m.last_seen) DESC,m.identity_id LIMIT ? OFFSET ?",
                args.toArray(new String[0]))) {
            while(c.moveToNext())hits.add(new SearchHit(c));
        }
        if(field==SearchField.ACCOUNT && IdentityRecognition.authenticated(query)) {
            args.clear();
            if(network!=null)args.add(network);
            condition=foldedSearch("a.value","x.mapping",true,args,query);
            args.add(str(limit+1));args.add(str(offset));
            try(Cursor c=db.rawQuery("SELECT x.id,x.network,x.mapping,a.value,x.first_seen,x.last_seen"
                    + " FROM account_anchors x JOIN atoms a ON a.id=x.account WHERE "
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

    // SQLite lower() is ASCII, as is IRC CASEMAPPING. All expressions and
    // columns are internally selected; query text is always bound separately.
    private static String foldedSearch(String column,String mapping,boolean exactLegacy,
                                       List<String> args,String query) {
        String ascii="lower("+column+")";
        String strict="replace(replace(replace("+ascii+",'[','{'),']','}'),char(92),'|')";
        String rfc="replace("+strict+",'^','~')";
        String fallback=exactLegacy?column:ascii;
        args.add(IdentityRecognition.fold(query,io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459));
        args.add(IdentityRecognition.fold(query,io.mrarm.chatlib.irc.IRCCaseMapping.STRICT_RFC1459));
        args.add(IdentityRecognition.fold(query,io.mrarm.chatlib.irc.IRCCaseMapping.ASCII));
        args.add(exactLegacy?query:IdentityRecognition.fold(query,io.mrarm.chatlib.irc.IRCCaseMapping.ASCII));
        return "(CASE "+mapping+" WHEN 2 THEN "+rfc+" WHEN 3 THEN "+strict
                +" WHEN 1 THEN "+ascii+" ELSE "+fallback+" END"
                +" = CASE "+mapping+" WHEN 2 THEN ? WHEN 3 THEN ? WHEN 1 THEN ? ELSE ? END)";
    }

    /** Active or suppressed evidence attached to one node. No implicit merges. */
    public static final class Membership {
        public final long node,other,lastSeen;
        public final String kind,key;
        public final boolean blocked;
        Membership(long node,long other,long lastSeen,String kind,String key,boolean blocked) {
            this.node=node;this.other=other;this.lastSeen=lastSeen;
            this.kind=kind;this.key=key;this.blocked=blocked;
        }
    }

    public static final class MembershipPage {
        public final List<Membership> rows;
        public final boolean complete;
        MembershipPage(List<Membership> rows,boolean complete) {
            this.rows=Collections.unmodifiableList(rows);this.complete=complete;
        }
    }

    /** Includes suppressed evidence, so a manual separation can be reversed.
     * A bound applies to the combined key and transition list. */
    public synchronized MembershipPage inspectMemberships(long id,long now,int limit) {
        checkLimit(limit);
        List<Membership> rows=new ArrayList<>();
        if(!file.exists())return new MembershipPage(rows,true);
        SQLiteDatabase db=store.getReadableDatabase();
        String cutoff=str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS);
        try(Cursor c=db.rawQuery("SELECT k.kind,a.value,b.value,d.value,k.last_seen,k.blocked"
                +" FROM recognition_keys k JOIN atoms a ON a.id=k.p1 JOIN atoms b ON b.id=k.p2"
                +" JOIN atoms d ON d.id=k.p3"
                +" WHERE k.identity_id=? AND k.last_seen>=? ORDER BY k.kind,k.p1,k.p2,k.p3 LIMIT ?",
                new String[]{str(id),cutoff,str(limit+1)})) {
            while(c.moveToNext()) {
                IdentityRecognition.Kind kind=kindFromCode(c.getInt(0));
                String packed=keyArity(kind)==2?IdentityRecognition.pack(c.getString(1),c.getString(2))
                        :IdentityRecognition.pack(c.getString(1),c.getString(2),c.getString(3));
                rows.add(new Membership(id,0,c.getLong(4),kind.name(),packed,c.getInt(5)!=0));
            }
        }
        if(rows.size()<=limit) {
            try(Cursor c=db.rawQuery("SELECT left_id,right_id,kind,last_seen,blocked FROM identity_links"
                    +" WHERE (left_id=? OR right_id=?) AND last_seen>=?"
                    +" ORDER BY last_seen DESC,left_id,right_id,kind LIMIT ?",
                    new String[]{str(id),str(id),cutoff,str(limit+1-rows.size())})) {
                while(c.moveToNext())rows.add(new Membership(id,c.getLong(0)==id?c.getLong(1):c.getLong(0),
                        c.getLong(3),c.getString(2),"",c.getInt(4)!=0));
            }
        }
        boolean complete=rows.size()<=limit;
        if(!complete)rows.remove(rows.size()-1);
        return new MembershipPage(rows,complete);
    }

    /**
     * Confirmed UI edit of an existing, still-valid membership. The generation
     * protects against a dialog left open across a clear/restore (IDs may be reused).
     * Compare the current blocked state too: do not overwrite a newer manual edit.
     */
    public synchronized boolean setMembershipBlocked(Membership m,long expectedGeneration,long now,boolean blocked) {
        if(m==null||expectedGeneration!=generation()||!file.exists()||m.blocked==blocked)return false;
        SQLiteDatabase db=store.getWritableDatabase();
        String cutoff=str(now-IdentityArchiveSettings.retentionDays(context)*DAY_MS);
        ContentValues update=new ContentValues();
        update.put("blocked",blocked?1:0);
        String previous=m.blocked?"1":"0";
        if(m.other!=0) {
            boolean changed = db.update("identity_links",update,"left_id=? AND right_id=? AND kind=? AND blocked=? AND last_seen>=?",
                    new String[]{str(Math.min(m.node,m.other)),str(Math.max(m.node,m.other)),m.kind,previous,cutoff})==1;
            if(changed) invalidateModerationEvidence();
            return changed;
        }
        long[] k=keyRefs(db,null,IdentityRecognition.Kind.valueOf(m.kind),m.key);
        boolean changed = db.update("recognition_keys",update,"identity_id=? AND kind=? AND p1=? AND p2=? AND p3=? AND blocked=?"
                        +" AND last_seen>=?",
                new String[]{str(m.node),str(k[0]),str(k[1]),str(k[2]),str(k[3]),previous,cutoff})==1;
        if(changed) invalidateModerationEvidence();
        return changed;
    }

    /** Render stored evidence without exposing the internal length-prefix encoding.
     * IP1/IP2 values are opaque cloak suffixes, never decoded IP addresses. */
    public static String describeKey(String kindName,String key) {
        IdentityRecognition.Kind kind=IdentityRecognition.Kind.valueOf(kindName);
        if(key.isEmpty())return "";
        String[] parts=IdentityRecognition.unpack(key,keyArity(kind));
        int start=(kind==IdentityRecognition.Kind.ACCOUNT||kind==IdentityRecognition.Kind.NICK_IDENT
                ||kind==IdentityRecognition.Kind.NICK_PROVIDER||kind==IdentityRecognition.Kind.NICK_IP1
                ||kind==IdentityRecognition.Kind.NICK_IP2)?1:0;
        if(kind==IdentityRecognition.Kind.NICK_IP1||kind==IdentityRecognition.Kind.NICK_IP2
                ||kind==IdentityRecognition.Kind.IDENT_IP1||kind==IdentityRecognition.Kind.IDENT_IP2) {
            int n=(kind==IdentityRecognition.Kind.NICK_IP2||kind==IdentityRecognition.Kind.IDENT_IP2)?3:2;
            String[] suffix=IdentityRecognition.unpack(parts[parts.length-1],n);
            parts[parts.length-1]=n==3?suffix[1]+"."+suffix[2]+".IP":suffix[1]+".IP";
        }
        return android.text.TextUtils.join(" + ",java.util.Arrays.copyOfRange(parts,start,parts.length));
    }

    private static void checkLimit(int limit) {
        if(limit<1||limit>512) throw new IllegalArgumentException("Invalid candidate limit");
    }

    /** Reversible rejection of one observed key on one node; later observations do not unblock it. */
    public synchronized void suppressKey(long id,String kind,String key,boolean blocked) {
        if(!file.exists())return;
        SQLiteDatabase db=store.getWritableDatabase();
        long[] k=keyRefs(db,null,IdentityRecognition.Kind.valueOf(kind),key);
        db.execSQL("UPDATE recognition_keys SET blocked=? WHERE identity_id=? AND kind=? AND p1=? AND p2=? AND p3=?",
                new Object[]{blocked?1:0,id,k[0],k[1],k[2],k[3]});
        invalidateModerationEvidence();
    }
    public synchronized void suppressTransition(long from,long to,String kind,boolean blocked) {
        if(!file.exists())return;
        store.getWritableDatabase().execSQL("UPDATE identity_links SET blocked=? WHERE left_id=? AND right_id=? AND kind=?",
                new Object[]{blocked?1:0,Math.min(from,to),Math.max(from,to),kind});
        invalidateModerationEvidence();
    }

    // Persistent codes are explicit: enum declaration order may change.
    private static int kindCode(IdentityRecognition.Kind kind) {
        switch(kind) {
            case ACCOUNT:return 1;
            case NICK_CHANGE:return 2;
            case NICK_IDENT:return 3;
            case NICK_PROVIDER:return 4;
            case NICK_IP1:return 5;
            case NICK_IP2:return 6;
            case HOST_IDENT:return 7;
            case IDENT_PROVIDER:return 8;
            case IDENT_IP1:return 9;
            case IDENT_IP2:return 10;
            case ACCOUNT_CHANGE:return 11;
            case CHGHOST:return 12;
            default:throw new IllegalArgumentException("Unknown identity criterion");
        }
    }

    private static IdentityRecognition.Kind kindFromCode(int code) {
        for(IdentityRecognition.Kind k:IdentityRecognition.Kind.values())
            if(kindCode(k)==code)return k;
        throw new IllegalArgumentException("Unknown identity criterion code");
    }

    private static int keyArity(IdentityRecognition.Kind kind) {
        switch(kind) {
            case NICK_IDENT:case NICK_PROVIDER:case NICK_IP1:case NICK_IP2:return 3;
            case ACCOUNT:case HOST_IDENT:case IDENT_PROVIDER:case IDENT_IP1:case IDENT_IP2:return 2;
            default:throw new IllegalArgumentException("Transition is not a recognition key");
        }
    }

    private static int mappingCode(io.mrarm.chatlib.irc.IRCCaseMapping mapping) {
        switch(mapping) {
            case ASCII:return 1;
            case RFC1459:return 2;
            case STRICT_RFC1459:return 3;
            default:throw new IllegalArgumentException("Unknown IRC case mapping");
        }
    }

    private static io.mrarm.chatlib.irc.IRCCaseMapping mappingFromCode(int code) {
        switch(code) {
            case 1:return io.mrarm.chatlib.irc.IRCCaseMapping.ASCII;
            case 2:return io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459;
            case 3:return io.mrarm.chatlib.irc.IRCCaseMapping.STRICT_RFC1459;
            default:throw new IllegalArgumentException("Unknown IRC case mapping code");
        }
    }

    private static String str(long v) { return Long.toString(v); }

    private static void rememberAccount(SQLiteDatabase db,String network,int mapping,long account,
                                        long first,long last) {
        db.execSQL("INSERT OR IGNORE INTO account_anchors(network,mapping,account,first_seen,last_seen)"
                + " VALUES(?,?,?,?,?)",new Object[]{network,mapping,account,first,last});
        db.execSQL("UPDATE account_anchors SET first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                + " WHERE network=? AND mapping=? AND account=?",
                new Object[]{first,last,network,mapping,account});
    }

    /** Stable account reference; does not imply continuity with any expired mask.
     * A null mapping explicitly requests legacy exact-case records only. */
    public synchronized AccountAnchor findAccountAnchor(String network,
            io.mrarm.chatlib.irc.IRCCaseMapping mapping,String account) {
        if(!file.exists())return null;
        return lookupAccountAnchor(store.getReadableDatabase(),network,mapping,account);
    }

    /** PVT ownership evidence is scoped to the chat-history server configuration.
     * This is not a graph node, and cannot be inferred by a nickname search.
     */
    public static final class PrivateBinding {
        public final long accountId, firstSeen, lastSeen;
        public final String account;
        public final boolean conflicted;
        PrivateBinding(Cursor c) {
            accountId=c.getLong(0);account=c.getString(1);
            firstSeen=c.getLong(2);lastSeen=c.getLong(3);conflicted=c.getInt(4)!=0;
        }
    }

    private static String queryKey(io.mrarm.chatlib.irc.IRCCaseMapping mapping,String nick) {
        return IdentityRecognition.fold(IdentityRecognition.clean(nick,64),mapping);
    }

    private static PrivateBinding readPrivateBinding(SQLiteDatabase db,String server,String network,
            io.mrarm.chatlib.irc.IRCCaseMapping mapping,String nick) {
        try(Cursor c=db.rawQuery("SELECT p.account_id,a.value,p.first_seen,p.last_seen,p.conflicted"
                + " FROM private_query_accounts p JOIN account_anchors x ON x.id=p.account_id"
                + " JOIN atoms a ON a.id=x.account WHERE p.server=? AND p.network=? AND p.mapping=? AND p.nick=?",
                new String[]{server,network,str(mappingCode(mapping)),queryKey(mapping,nick)})) {
            return c.moveToFirst()?new PrivateBinding(c):null;
        }
    }

    public synchronized PrivateBinding findPrivateBinding(String server,String network,
            io.mrarm.chatlib.irc.IRCCaseMapping mapping,String nick) {
        if(mapping==null||!file.exists()||!IdentityArchiveSettings.isEnabled(context))return null;
        return readPrivateBinding(store.getReadableDatabase(),server,network,mapping,nick);
    }

    /** Called only with a live PVT's authenticated sender (account-tag, or
     * verified WHOIS for that same observed mask). Never bind from a bare nick,
     * a historical archive search or a general channel observation.
     * A different observed account makes the existing binding conflicted;
     * it is not silently replaced or used for automatic reconnection.
     */
    public synchronized boolean rememberPrivateAccount(String server,IdentityRecognition.Sample sample,
                                                        long expectedGeneration,boolean allowCreate) {
        if(expectedGeneration!=generation()||!IdentityArchiveSettings.isEnabled(context)||sample==null
                ||!sample.valid()||sample.ident.isEmpty()||sample.host.isEmpty()
                ||!IdentityRecognition.authenticated(sample.account))return false;
        server=IdentityRecognition.clean(server,128);
        if(server.isEmpty())return false;
        String nick=queryKey(sample.mapping,sample.nick);
        SQLiteDatabase db=store.getWritableDatabase();
        db.beginTransaction();
        try {
            PrivateBinding previous=readPrivateBinding(db,server,sample.network,sample.mapping,sample.nick);
            if(previous==null&&!allowCreate)return false;
            long account=atom(db,new HashMap<>(),IdentityRecognition.fold(sample.account,sample.mapping));
            int mapping=mappingCode(sample.mapping);
            rememberAccount(db,sample.network,mapping,account,sample.at,sample.at);
            AccountAnchor anchor=lookupAccountAnchor(db,sample.network,sample.mapping,sample.account);
            if(anchor==null)throw new IllegalStateException("Missing private account anchor");
            db.execSQL("INSERT OR IGNORE INTO private_query_accounts(server,network,mapping,nick,account_id,first_seen,last_seen)"
                    + " VALUES(?,?,?,?,?,?,?)",new Object[]{server,sample.network,mapping,nick,anchor.id,sample.at,sample.at});
            db.execSQL("UPDATE private_query_accounts SET conflicted=CASE WHEN account_id<>? THEN 1 ELSE conflicted END,"
                    + " first_seen=min(first_seen,?),last_seen=max(last_seen,?)"
                    + " WHERE server=? AND network=? AND mapping=? AND nick=?",
                    new Object[]{anchor.id,sample.at,sample.at,server,sample.network,mapping,nick});
            PrivateBinding result=readPrivateBinding(db,server,sample.network,sample.mapping,sample.nick);
            db.setTransactionSuccessful();
            return result!=null&&!result.conflicted&&result.accountId==anchor.id;
        } finally {db.endTransaction();}
    }

    /** A local move may never overwrite another private history binding.
     * Account IDs and observation-node IDs remain distinct.
     */
    public synchronized boolean canMovePrivateBinding(String server,String network,
            io.mrarm.chatlib.irc.IRCCaseMapping mapping,String oldNick,String newNick,long accountId,
            long expectedGeneration) {
        if(expectedGeneration!=generation()||mapping==null||!file.exists()
                ||!IdentityArchiveSettings.isEnabled(context)||mapping.equals(oldNick,newNick))return false;
        SQLiteDatabase db=store.getReadableDatabase();
        PrivateBinding old=readPrivateBinding(db,server,network,mapping,oldNick);
        return old!=null&&!old.conflicted&&old.accountId==accountId
                &&readPrivateBinding(db,server,network,mapping,newNick)==null;
    }

    /** Commit metadata only after the history storage reports a successful
     * non-merging rename. If another binding appeared, leave it untouched.
     */
    public synchronized boolean movePrivateBinding(String server,String network,
            io.mrarm.chatlib.irc.IRCCaseMapping mapping,String oldNick,String newNick,long accountId,
            long expectedGeneration) {
        if(!canMovePrivateBinding(server,network,mapping,oldNick,newNick,accountId,expectedGeneration))return false;
        ContentValues update=new ContentValues();
        update.put("nick",queryKey(mapping,newNick));
        return store.getWritableDatabase().update("private_query_accounts",update,
                "server=? AND network=? AND mapping=? AND nick=? AND account_id=? AND conflicted=0",
                new String[]{server,network,str(mappingCode(mapping)),queryKey(mapping,oldNick),str(accountId)})==1;
    }

    public synchronized AccountAnchor readAccountAnchor(long id) {
        if(id<=0||!file.exists())return null;
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT x.id,x.network,x.mapping,a.value,x.first_seen,x.last_seen"
                + " FROM account_anchors x JOIN atoms a ON a.id=x.account WHERE x.id=?",
                new String[]{str(id)})) {
            return c.moveToFirst()?new AccountAnchor(c):null;
        }
    }

    private static AccountAnchor lookupAccountAnchor(SQLiteDatabase db,String network,
            io.mrarm.chatlib.irc.IRCCaseMapping mapping,String account) {
        network=IdentityRecognition.clean(network,256);
        account=IdentityRecognition.clean(account,64);
        if(network.isEmpty()||!IdentityRecognition.authenticated(account))return null;
        if(mapping!=null)account=IdentityRecognition.fold(account,mapping);
        try(Cursor c=db.rawQuery("SELECT x.id,x.network,x.mapping,a.value,x.first_seen,x.last_seen"
                + " FROM account_anchors x JOIN atoms a ON a.id=x.account"
                + " WHERE x.network=? AND x.mapping=? AND a.value=?",
                new String[]{network,str(mapping==null?0:mappingCode(mapping)),account})) {
            return c.moveToFirst()?new AccountAnchor(c):null;
        }
    }

    /** Null batch means read-only lookup: no atom is created by a query. */
    private static long ref(SQLiteDatabase db, Map<String,Long> batch,String value) {
        if(batch!=null)return atom(db,batch,value);
        try(Cursor c=db.rawQuery("SELECT id FROM atoms WHERE value=?",new String[]{value})) {
            return c.moveToFirst()?c.getLong(0):0;
        }
    }

    private static long[] tupleRefs(SQLiteDatabase db,Map<String,Long> batch,IdentityRecognition.Sample s) {
        return new long[]{mappingCode(s.mapping),ref(db,batch,s.nick),ref(db,batch,s.ident),
                ref(db,batch,s.host),ref(db,batch,s.account),ref(db,batch,s.isolatedScope)};
    }

    private static long lookupNode(SQLiteDatabase db,long[] t,String network,long cutoff) {
        for(long component:t)if(component==0)return 0;
        try(Cursor c=db.rawQuery("SELECT x.identity_id FROM observed_nodes x JOIN identities t ON t.id=x.identity_id"
                + " WHERE x.mapping=? AND x.nick=? AND x.ident=? AND x.host=? AND x.account=? AND x.scope=?"
                + " AND t.network=? AND x.last_seen>=? ORDER BY x.last_seen DESC,x.identity_id LIMIT 1",
                new String[]{str(t[0]),str(t[1]),str(t[2]),str(t[3]),str(t[4]),str(t[5]),network,str(cutoff)})) {
            return c.moveToFirst()?c.getLong(0):0;
        }
    }

    /** Keep one actual latest mask per scoped technical segment, never synthesize
     * historical nick/account combinations. Alias and account dates stay separate. */
    private static void compactSessionMasks(SQLiteDatabase db,long id) {
        db.execSQL("DELETE FROM masks WHERE identity_id=? AND EXISTS(SELECT 1 FROM observed_nodes o"
                + " WHERE o.identity_id=masks.identity_id AND (o.nick<>masks.nick OR o.ident<>masks.ident"
                + " OR o.host<>masks.host OR o.account<>masks.account))",new Object[]{id});
    }

    /** A scope belongs to one collector transport and one continuous segment.
     * A lookup cannot refresh old evidence. */
    private static long sessionNode(SQLiteDatabase db,IdentityRecognition.Sample s,long cutoff,boolean requireMask) {
        if(s.sessionScope.isEmpty())return 0;
        long id;
        try(Cursor row=db.rawQuery("SELECT x.identity_id,x.mapping,x.ident,x.host,x.account,x.last_seen,t.network"
                + " FROM identity_sessions x JOIN identities t ON t.id=x.identity_id WHERE x.scope=?",
                new String[]{s.sessionScope})) {
            if(!row.moveToFirst())return 0;
            if(row.getLong(5)<cutoff) {
                if(!requireMask)db.delete("identity_sessions","scope=?",new String[]{s.sessionScope});
                return 0;
            }
            String account=row.getString(4);
            if(requireMask && IdentityRecognition.authenticated(s.account) && account.isEmpty())return 0;
            if(row.getInt(1)!=mappingCode(s.mapping)||!s.ident.equals(row.getString(2))
                    ||!s.host.equalsIgnoreCase(row.getString(3))||!s.network.equals(row.getString(6))
                    ||(IdentityRecognition.authenticated(s.account)&&!account.isEmpty()
                    &&!account.equals(IdentityRecognition.fold(s.account,s.mapping)))) {
                if(requireMask)return 0;
                throw new IllegalStateException("Invalid live identity segment");
            }
            id=row.getLong(0);
        }
        if(requireMask) {
            // The token already proves continuity and the authenticated account
            // (if supplied). Require a real, still retained nickname observation;
            // do not reconstruct an old full mask from independent fields.
            try(Cursor row=db.rawQuery("SELECT 1 FROM identity_aliases x JOIN atoms n ON n.id=x.nick"
                    + " WHERE x.identity_id=? AND n.value=? AND x.last_seen>=? LIMIT 1",
                    new String[]{str(id),s.nick,str(cutoff)})) {
                if(!row.moveToFirst())return 0;
            }
        }
        return id;
    }

    /** A distinctive exact anonymous mask is one technical observation, even
     * across reconnects. Never adopt a previously authenticated identity. */
    private static long lookupAnonymousMask(SQLiteDatabase db,long[] t,String network,long cutoff) {
        for(int i=0;i<4;i++)if(t[i]==0)return 0;
        try(Cursor row=db.rawQuery("SELECT o.identity_id FROM observed_nodes o"
                + " JOIN identities x ON x.id=o.identity_id JOIN atoms a ON a.id=o.account"
                + " WHERE x.network=? AND o.mapping=? AND o.nick=? AND o.ident=? AND o.host=?"
                + " AND a.value IN ('','*') AND o.last_seen>=?"
                + " AND NOT EXISTS(SELECT 1 FROM accounts k WHERE k.identity_id=o.identity_id)"
                + " AND NOT EXISTS(SELECT 1 FROM identity_sessions s WHERE s.identity_id=o.identity_id AND s.account<>'')"
                + " ORDER BY o.last_seen DESC,o.identity_id LIMIT 1",
                new String[]{network,str(t[0]),str(t[1]),str(t[2]),str(t[3]),str(cutoff)})) {
            return row.moveToFirst()?row.getLong(0):0;
        }
    }

    /** Resume only an exact authenticated raw mask, not a nick-only or host-only guess. */
    private static long lookupAuthenticatedMask(SQLiteDatabase db,long[] t,String network,long cutoff) {
        for(int i=0;i<5;i++)if(t[i]==0)return 0;
        try(Cursor row=db.rawQuery("SELECT m.identity_id FROM masks m JOIN identities x ON x.id=m.identity_id"
                + " JOIN observed_nodes o ON o.identity_id=m.identity_id WHERE x.network=? AND o.mapping=?"
                + " AND m.nick=? AND m.ident=? AND m.host=? AND m.account=? AND m.last_seen>=?"
                + " ORDER BY m.last_seen DESC,m.identity_id LIMIT 2",
                new String[]{network,str(t[0]),str(t[1]),str(t[2]),str(t[3]),str(t[4]),str(cutoff)})) {
            if(!row.moveToFirst())return 0;
            long id=row.getLong(0);
            return row.moveToNext()?0:id;
        }
    }

    private static long[] keyRefs(SQLiteDatabase db,Map<String,Long> batch,IdentityRecognition.Kind kind,String packed) {
        String[] parts=IdentityRecognition.unpack(packed,keyArity(kind));
        return new long[]{kindCode(kind),ref(db,batch,parts[0]),ref(db,batch,parts[1]),
                ref(db,batch,parts.length==3?parts[2]:"")};
    }

    private static long atom(SQLiteDatabase db, Map<String, Long> batch, String value) {
        Long found = batch.get(value);
        if (found != null) return found;
        db.execSQL("INSERT OR IGNORE INTO atoms(value) VALUES(?)", new Object[]{value});
        try (Cursor c = db.rawQuery("SELECT id FROM atoms WHERE value=?", new String[]{value})) {
            if (!c.moveToFirst()) throw new IllegalStateException("Missing identity atom");
            long id = c.getLong(0);
            batch.put(value, id);
            return id;
        }
    }

    public synchronized Snapshot readIdentity(long id) {
        Snapshot hit = cache.get(id);
        if (hit != null) return hit;
        if (!file.exists()) return null;
        SQLiteDatabase db = store.getReadableDatabase();
        try (Cursor c = db.rawQuery("SELECT network,first_seen,last_seen FROM identities WHERE id=?",
                new String[]{Long.toString(id)})) {
            if (!c.moveToFirst()) return null;
            Snapshot snapshot = new Snapshot(id,c.getString(0),c.getLong(1),c.getLong(2),
                    readMasksInternal(db,id,0,SNAPSHOT_LIMIT+1));
            if (snapshot.complete && snapshot.estimatedBytes() <= CACHE_BYTES) {
                cache.put(id,snapshot);
                cacheBytes += snapshot.estimatedBytes();
                Iterator<Map.Entry<Long, Snapshot>> it = cache.entrySet().iterator();
                while ((cache.size() > CACHE_IDENTITIES || cacheBytes > CACHE_BYTES) && it.hasNext()) {
                    cacheBytes -= it.next().getValue().estimatedBytes();
                    it.remove();
                }
            }
            return snapshot;
        }
    }

    public static final class SessionEvent {
        public final long at;
        public final String kind,beforeNick,afterNick,account;
        SessionEvent(Cursor c) {
            at=c.getLong(0);kind=c.getString(1);beforeNick=c.getString(2);
            afterNick=c.getString(3);account=c.getString(4);
        }
    }

    public synchronized List<SessionEvent> readSessionEvents(long id,long now,int limit) {
        checkLimit(limit);
        List<SessionEvent> result=new ArrayList<>();
        if(!file.exists())return result;
        long cutoff=now-IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        try(Cursor c=store.getReadableDatabase().rawQuery(
                "SELECT at,kind,before_nick,after_nick,account FROM identity_session_events"
                + " WHERE identity_id=? AND at>=? ORDER BY at DESC,kind,before_nick,after_nick,account LIMIT ?",
                new String[]{str(id),str(cutoff),str(limit)})) {
            while(c.moveToNext())result.add(new SessionEvent(c));
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized List<Mask> readMasks(long id, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > BATCH_LIMIT) throw new IllegalArgumentException("Invalid page");
        if (!file.exists()) return Collections.emptyList();
        return Collections.unmodifiableList(readMasksInternal(store.getReadableDatabase(),id,offset,limit));
    }

    private List<Mask> readMasksInternal(SQLiteDatabase db, long id, int offset, int limit) {
        List<Mask> rows = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT n.value,i.value,h.value,a.value,m.first_seen,m.last_seen"
                + " FROM masks m JOIN atoms n ON n.id=m.nick JOIN atoms i ON i.id=m.ident"
                + " JOIN atoms h ON h.id=m.host JOIN atoms a ON a.id=m.account"
                + " WHERE m.identity_id=? ORDER BY m.last_seen DESC,m.nick,m.ident,m.host,m.account LIMIT ? OFFSET ?",
                new String[]{Long.toString(id),Integer.toString(limit),Integer.toString(offset)})) {
            while (c.moveToNext()) rows.add(new Mask(c));
        }
        return rows;
    }

    /** Exact raw account memberships in the technical archive; use
     * findAccountAnchor() for the separate permanent account record. */
    public synchronized List<Long> findAccount(String network, String account, int offset, int limit) {
        network = value(network,256,true);
        account = value(account,64,true);
        if ("*".equals(account) || "0".equals(account) || offset < 0 || limit < 1 || limit > BATCH_LIMIT)
            throw new IllegalArgumentException("Invalid account query");
        if (!file.exists()) return Collections.emptyList();
        List<Long> ids = new ArrayList<>();
        try (Cursor c = store.getReadableDatabase().rawQuery("SELECT x.identity_id FROM accounts x"
                + " JOIN atoms a ON a.id=x.account JOIN identities t ON t.id=x.identity_id"
                + " WHERE t.network=? AND a.value=? AND x.last_seen>=? ORDER BY x.identity_id LIMIT ? OFFSET ?",
                new String[]{network,account,str(System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*DAY_MS),
                        Integer.toString(limit),Integer.toString(offset)})) {
            while (c.moveToNext()) ids.add(c.getLong(0));
        }
        return Collections.unmodifiableList(ids);
    }

    private void invalidate(long id) {
        Snapshot old = cache.remove(id);
        if (old != null) cacheBytes -= old.estimatedBytes();
    }

    private void clearCache() {
        cache.clear();
        cacheBytes = 0;
    }

    /** Run at startup and after batches, at most daily unless retention was changed. */
    public synchronized void maintain(long now, boolean force) {
        if (now <= 0) throw new IllegalArgumentException("Invalid timestamp");
        if (!file.exists() || (!force && lastPrune != 0 && now >= lastPrune && now-lastPrune < DAY_MS)) return;
        long cutoff = now - IdentityArchiveSettings.retentionDays(context)*DAY_MS;
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("masks","last_seen < ?",new String[]{Long.toString(cutoff)});
            db.delete("observed_nodes","last_seen < ?",new String[]{Long.toString(cutoff)});
            // Permanent account metadata lives in account_anchors, not old
            // observation nodes. All graph memberships (including ACCOUNT) expire.
            db.delete("recognition_keys","last_seen < ?",new String[]{str(cutoff)});
            db.delete("identity_sessions","last_seen < ?",new String[]{str(cutoff)});
            db.delete("identity_aliases","last_seen < ?",new String[]{str(cutoff)});
            db.delete("identity_session_events","at < ?",new String[]{str(cutoff)});
            db.delete("accounts","last_seen < ?",new String[]{str(cutoff)});
            db.execSQL("DELETE FROM recognition_dates WHERE last_seen<? AND identity_id NOT IN"
                    + " (SELECT identity_id FROM recognition_keys)",new Object[]{cutoff});
            db.delete("identity_links","last_seen < ?",new String[]{Long.toString(cutoff)});
            db.execSQL("DELETE FROM identities WHERE last_seen < ?"
                    + " AND id NOT IN (SELECT identity_id FROM masks)"
                    + " AND id NOT IN (SELECT identity_id FROM accounts)"
                    + " AND id NOT IN (SELECT left_id FROM identity_links UNION SELECT right_id FROM identity_links)",
                    new Object[]{cutoff});
            db.execSQL("DELETE FROM atoms WHERE id NOT IN (SELECT nick FROM masks UNION SELECT ident FROM masks"
                    + " UNION SELECT host FROM masks UNION SELECT account FROM masks UNION SELECT account FROM accounts"
                    + " UNION SELECT nick FROM observed_nodes UNION SELECT ident FROM observed_nodes"
                    + " UNION SELECT host FROM observed_nodes UNION SELECT account FROM observed_nodes"
                    + " UNION SELECT scope FROM observed_nodes UNION SELECT p1 FROM recognition_keys"
                    + " UNION SELECT p2 FROM recognition_keys UNION SELECT p3 FROM recognition_keys"
                    + " UNION SELECT nick FROM identity_aliases UNION SELECT account FROM account_anchors)");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        // Freed pages are reused by SQLite; no expensive VACUUM on the IRC/UI thread.
        clearCache();
        lastPrune = now;
    }

    /** Worker-only, aggregate diagnostics: includes transient SQLite sidecars. */
    long diskBytes() {
        long size=file.length();
        for(String suffix:new String[]{"-wal","-shm","-journal"})
            size+=new File(file.getPath()+suffix).length();
        return size;
    }

    public synchronized void close() {
        store.close();
        archiveInstance = null;
        clearCache();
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

    private static final class Store extends SQLiteOpenHelper {
        Store(Context context, String path) { super(context,path,null,10); }
        @Override public void onConfigure(SQLiteDatabase db) {
            db.setForeignKeyConstraintsEnabled(true);
        }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE identities(id INTEGER PRIMARY KEY AUTOINCREMENT,network TEXT NOT NULL,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX identities_network ON identities(network)");
            db.execSQL("CREATE TABLE atoms(id INTEGER PRIMARY KEY,value TEXT NOT NULL UNIQUE)");
            db.execSQL("CREATE TABLE masks(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "nick INTEGER NOT NULL REFERENCES atoms(id),ident INTEGER NOT NULL REFERENCES atoms(id),"
                    + "host INTEGER NOT NULL REFERENCES atoms(id),account INTEGER NOT NULL REFERENCES atoms(id),"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "PRIMARY KEY(identity_id,nick,ident,host,account)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX masks_last ON masks(last_seen)");
            db.execSQL("CREATE TABLE accounts(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "account INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "PRIMARY KEY(identity_id,account)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX accounts_lookup ON accounts(account,identity_id)");
            createRecognitionTables(db);
            createAccountAnchors(db);
            createPrivateBindings(db);
            createMetadata(db);
            createSessionStorage(db);
            createAliasStorage(db);
        }
        private void createAliasStorage(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS identity_aliases(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "nick INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "PRIMARY KEY(identity_id,nick)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX IF NOT EXISTS identity_alias_expiry ON identity_aliases(last_seen)");
        }
        private void createSessionStorage(SQLiteDatabase db) {
            // Existing IDs and blocked memberships are preserved; never merge
            // earlier nodes during an upgrade.
            boolean dated=false;
            try(Cursor c=db.rawQuery("PRAGMA table_info(recognition_keys)",null)) {
                while(c.moveToNext())if("last_seen".equals(c.getString(1)))dated=true;
            }
            if(!dated) {
                db.execSQL("ALTER TABLE recognition_keys ADD COLUMN first_seen INTEGER NOT NULL DEFAULT 0");
                db.execSQL("ALTER TABLE recognition_keys ADD COLUMN last_seen INTEGER NOT NULL DEFAULT 0");
                db.execSQL("UPDATE recognition_keys SET first_seen=coalesce((SELECT first_seen FROM recognition_dates d"
                        + " WHERE d.identity_id=recognition_keys.identity_id),0),last_seen=coalesce((SELECT last_seen"
                        + " FROM recognition_dates d WHERE d.identity_id=recognition_keys.identity_id),0)");
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS recognition_key_expiry ON recognition_keys(last_seen)");
            db.execSQL("CREATE TABLE IF NOT EXISTS identity_sessions(scope TEXT PRIMARY KEY,"
                    + "identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "mapping INTEGER NOT NULL,ident TEXT NOT NULL,host TEXT NOT NULL,account TEXT NOT NULL,last_seen INTEGER NOT NULL) WITHOUT ROWID");
            db.execSQL("CREATE INDEX IF NOT EXISTS identity_sessions_expiry ON identity_sessions(last_seen)");
            db.execSQL("CREATE TABLE IF NOT EXISTS identity_session_events(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "at INTEGER NOT NULL,kind TEXT NOT NULL,before_nick TEXT NOT NULL,after_nick TEXT NOT NULL,account TEXT NOT NULL,"
                    + "PRIMARY KEY(identity_id,at,kind,before_nick,after_nick,account)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX IF NOT EXISTS identity_session_events_expiry ON identity_session_events(at)");
        }
        private void createMetadata(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS identity_metadata(id INTEGER PRIMARY KEY CHECK(id=1),instance TEXT NOT NULL)");
            db.execSQL("INSERT OR IGNORE INTO identity_metadata(id,instance) VALUES(1,?)",
                    new Object[]{java.util.UUID.randomUUID().toString()});
        }
        private void createPrivateBindings(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE private_query_accounts(server TEXT NOT NULL,network TEXT NOT NULL,"
                    + "mapping INTEGER NOT NULL,nick TEXT NOT NULL,account_id INTEGER NOT NULL"
                    + " REFERENCES account_anchors(id) ON DELETE CASCADE,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "conflicted INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(server,network,mapping,nick)) WITHOUT ROWID");
        }
        private void createAccountAnchors(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE account_anchors(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "network TEXT NOT NULL,mapping INTEGER NOT NULL CHECK(mapping BETWEEN 0 AND 3),"
                    + "account INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                    + "UNIQUE(network,mapping,account))");
        }

        /** Aggregate prior authenticated account observations without changing
         * active graph memberships or their blocked flags. No new graph edges. */
        private void migrateAccountAnchors(SQLiteDatabase db) {
            db.execSQL("INSERT INTO account_anchors(network,mapping,account,first_seen,last_seen)"
                    + " SELECT t.network,CASE m.value WHEN 'ASCII' THEN 1 WHEN 'RFC1459' THEN 2"
                    + " WHEN 'STRICT_RFC1459' THEN 3 ELSE -1 END,k.p2,min(d.first_seen),max(d.last_seen)"
                    + " FROM recognition_keys k JOIN recognition_dates d ON d.identity_id=k.identity_id"
                    + " JOIN identities t ON t.id=k.identity_id JOIN atoms m ON m.id=k.p1"
                    + " WHERE k.kind=1 GROUP BY t.network,k.p1,k.p2");
            // Phase-1 records with no recognition account key have no reliable
            // mapping metadata. Preserve exact names in a separate scope.
            db.execSQL("INSERT INTO account_anchors(network,mapping,account,first_seen,last_seen)"
                    + " SELECT t.network,0,a.account,min(a.first_seen),max(a.last_seen)"
                    + " FROM accounts a JOIN identities t ON t.id=a.identity_id"
                    + " WHERE NOT EXISTS(SELECT 1 FROM recognition_keys k WHERE k.identity_id=a.identity_id AND k.kind=1)"
                    + " GROUP BY t.network,a.account");
        }

        private void createCompactTables(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE observed_nodes(identity_id INTEGER PRIMARY KEY REFERENCES identities(id) ON DELETE CASCADE,"
                    + "mapping INTEGER NOT NULL,nick INTEGER NOT NULL REFERENCES atoms(id),"
                    + "ident INTEGER NOT NULL REFERENCES atoms(id),host INTEGER NOT NULL REFERENCES atoms(id),"
                    + "account INTEGER NOT NULL REFERENCES atoms(id),scope INTEGER NOT NULL REFERENCES atoms(id),last_seen INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX observed_nodes_lookup ON observed_nodes(mapping,nick,ident,host,account,scope,last_seen)");
            db.execSQL("CREATE TABLE recognition_keys(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "kind INTEGER NOT NULL,p1 INTEGER NOT NULL REFERENCES atoms(id),p2 INTEGER NOT NULL REFERENCES atoms(id),"
                    + "p3 INTEGER NOT NULL REFERENCES atoms(id),"
                    + "blocked INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(identity_id,kind,p1,p2,p3)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX recognition_lookup ON recognition_keys(kind,p1,p2,p3)");
            db.execSQL("CREATE TABLE recognition_dates(identity_id INTEGER PRIMARY KEY REFERENCES identities(id) ON DELETE CASCADE,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX recognition_dates_expiry ON recognition_dates(last_seen)");
        }

        private void createRecognitionTables(SQLiteDatabase db) {
            createCompactTables(db);
            db.execSQL("CREATE TABLE identity_links(left_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                    + "right_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,kind TEXT NOT NULL,"
                    + "first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,blocked INTEGER NOT NULL DEFAULT 0,"
                    + "CHECK(left_id<right_id),PRIMARY KEY(left_id,right_id,kind)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX identity_links_right ON identity_links(right_id)");
            db.execSQL("CREATE INDEX identity_links_expiry ON identity_links(last_seen)");
        }
        /** SQLiteOpenHelper wraps the upgrade in a transaction. Never drop old
         * evidence before all compact rows have been copied successfully. */
        private void migrateCompact(SQLiteDatabase db) {
            db.execSQL("DROP INDEX observed_nodes_lookup");
            db.execSQL("DROP INDEX recognition_lookup");
            db.execSQL("DROP INDEX recognition_expiry");
            db.execSQL("ALTER TABLE observed_nodes RENAME TO observed_nodes_legacy");
            db.execSQL("ALTER TABLE recognition_keys RENAME TO recognition_keys_legacy");
            createCompactTables(db);
            Map<String,Long> batch=new HashMap<>();
            // Page by old identity id; do not retain all decoded tuples in RAM.
            long last=0;
            while(true) {
                int count=0;
                try(Cursor c=db.rawQuery("SELECT x.identity_id,a.value,x.last_seen,t.network"
                        + " FROM observed_nodes_legacy x JOIN atoms a ON a.id=x.tuple"
                        + " JOIN identities t ON t.id=x.identity_id WHERE x.identity_id>?"
                        + " ORDER BY x.identity_id LIMIT 256",new String[]{str(last)})) {
                    while(c.moveToNext()) {
                        last=c.getLong(0);
                        String[] t=IdentityRecognition.unpack(c.getString(1),7);
                        if(!t[0].equals(c.getString(3)))throw new IllegalStateException("Invalid legacy network scope");
                        db.execSQL("INSERT INTO observed_nodes VALUES(?,?,?,?,?,?,?,?)",
                                new Object[]{last,mappingCode(io.mrarm.chatlib.irc.IRCCaseMapping.valueOf(t[1])),
                                        atom(db,batch,t[2]),atom(db,batch,t[3]),atom(db,batch,t[4]),
                                        atom(db,batch,t[5]),atom(db,batch,t[6]),c.getLong(2)});
                        count++;
                    }
                }
                batch.clear();
                if(count<256)break;
            }
            // Decode each distinct legacy key once, then copy memberships with SQL.
            // Temporary mapping uses SQLite rather than an unbounded Java hash map.
            db.execSQL("CREATE TABLE identity_key_migration(kind TEXT NOT NULL,key_atom INTEGER NOT NULL,"
                    + "code INTEGER NOT NULL,p1 INTEGER NOT NULL,p2 INTEGER NOT NULL,p3 INTEGER NOT NULL,"
                    + "PRIMARY KEY(kind,key_atom)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX legacy_key_migration_lookup ON recognition_keys_legacy(kind,key_atom)");
            for(IdentityRecognition.Kind kind:IdentityRecognition.Kind.values()) {
                if(kind==IdentityRecognition.Kind.NICK_CHANGE||kind==IdentityRecognition.Kind.ACCOUNT_CHANGE
                        ||kind==IdentityRecognition.Kind.CHGHOST)continue;
                long after=0;
                while(true) {
                    int count=0;
                    try(Cursor c=db.rawQuery("SELECT DISTINCT k.key_atom,a.value FROM recognition_keys_legacy k"
                            + " JOIN atoms a ON a.id=k.key_atom WHERE k.kind=? AND k.key_atom>?"
                            + " ORDER BY k.key_atom LIMIT 256",new String[]{kind.name(),str(after)})) {
                        while(c.moveToNext()) {
                            after=c.getLong(0);
                            long[] k=keyRefs(db,batch,kind,c.getString(1));
                            db.execSQL("INSERT INTO identity_key_migration VALUES(?,?,?,?,?,?)",
                                    new Object[]{kind.name(),after,k[0],k[1],k[2],k[3]});
                            count++;
                        }
                    }
                    batch.clear();
                    if(count<256)break;
                }
            }
            // v2/v3 write the same timestamp pair to every key of an exact
            // tuple. Verify the invariant before sharing dates, not afterwards.
            // A database outside this invariant must not be silently rewritten.
            try(Cursor c=db.rawQuery("SELECT identity_id FROM recognition_keys_legacy GROUP BY identity_id"
                    + " HAVING min(first_seen)<>max(first_seen) OR min(last_seen)<>max(last_seen) LIMIT 1",null)) {
                if(c.moveToFirst())throw new IllegalStateException("Inconsistent legacy recognition dates");
            }
            db.execSQL("INSERT INTO recognition_dates SELECT identity_id,min(first_seen),max(last_seen)"
                    + " FROM recognition_keys_legacy GROUP BY identity_id");
            db.execSQL("INSERT INTO recognition_keys(identity_id,kind,p1,p2,p3,blocked)"
                    + " SELECT k.identity_id,m.code,m.p1,m.p2,m.p3,k.blocked"
                    + " FROM recognition_keys_legacy k JOIN identity_key_migration m"
                    + " ON m.kind=k.kind AND m.key_atom=k.key_atom");
            if(count(db,"observed_nodes")!=count(db,"observed_nodes_legacy")
                    ||count(db,"recognition_keys")!=count(db,"recognition_keys_legacy"))
                throw new IllegalStateException("Incomplete compact identity migration");
            db.execSQL("DROP TABLE identity_key_migration");
            db.execSQL("DROP TABLE recognition_keys_legacy");
            db.execSQL("DROP TABLE observed_nodes_legacy");
            db.execSQL("DELETE FROM atoms WHERE id NOT IN (SELECT nick FROM masks UNION SELECT ident FROM masks"
                    + " UNION SELECT host FROM masks UNION SELECT account FROM masks UNION SELECT account FROM accounts"
                    + " UNION SELECT nick FROM observed_nodes UNION SELECT ident FROM observed_nodes"
                    + " UNION SELECT host FROM observed_nodes UNION SELECT account FROM observed_nodes"
                    + " UNION SELECT scope FROM observed_nodes UNION SELECT p1 FROM recognition_keys"
                    + " UNION SELECT p2 FROM recognition_keys UNION SELECT p3 FROM recognition_keys)");
        }

        private long count(SQLiteDatabase db,String table) {
            try(Cursor c=db.rawQuery("SELECT count(*) FROM "+table,null)) {
                if(!c.moveToFirst())throw new IllegalStateException("Missing identity count");
                return c.getLong(0);
            }
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if(newVersion!=10||oldVersion<1||oldVersion>9)
                throw new IllegalStateException("Unsupported identity archive migration");
            if(oldVersion==1) createRecognitionTables(db);
            else if(oldVersion==2||oldVersion==3) migrateCompact(db);
            if(oldVersion<5) {
                createAccountAnchors(db);
                migrateAccountAnchors(db);
            }
            // Existing account observations do not prove ownership of a PVT.
            // Never backfill query bindings from a nickname/account search.
            if(oldVersion<6) createPrivateBindings(db);
            createMetadata(db);
            createSessionStorage(db);
            createAliasStorage(db);
            // Compact v8 nodes only when transport-local continuity was recorded.
            // Do not merge unrelated IDs or discard dated nickname/account keys.
            db.execSQL("INSERT OR IGNORE INTO identity_aliases(identity_id,nick,first_seen,last_seen)"
                    + " SELECT m.identity_id,m.nick,min(m.first_seen),max(m.last_seen) FROM masks m"
                    + " WHERE EXISTS(SELECT 1 FROM identity_sessions s WHERE s.identity_id=m.identity_id)"
                    + " GROUP BY m.identity_id,m.nick");
            db.execSQL("DELETE FROM masks WHERE EXISTS(SELECT 1 FROM identity_sessions s WHERE s.identity_id=masks.identity_id)"
                    + " AND EXISTS(SELECT 1 FROM observed_nodes o WHERE o.identity_id=masks.identity_id"
                    + " AND (o.nick<>masks.nick OR o.ident<>masks.ident OR o.host<>masks.host OR o.account<>masks.account))");
            if(oldVersion>=8)compactDuplicateMasks(db);
        }

        /** One-shot cleanup of duplicate anonymous technical observations.
         * No redirect table or compatibility history. Explicitly linked or
         * excluded observations and previously authenticated nodes stay separate. */
        private void compactDuplicateMasks(SQLiteDatabase db) {
            db.execSQL("CREATE TEMP TABLE duplicate_candidates AS SELECT o.identity_id,x.network,o.mapping,o.nick,o.ident,o.host,o.last_seen"
                    + " FROM observed_nodes o JOIN identities x ON x.id=o.identity_id JOIN atoms a ON a.id=o.account"
                    + " WHERE a.value IN ('','*')"
                    + " AND EXISTS(SELECT 1 FROM recognition_keys k WHERE k.identity_id=o.identity_id AND k.kind="+kindCode(IdentityRecognition.Kind.HOST_IDENT)+")"
                    + " AND EXISTS(SELECT 1 FROM masks m WHERE m.identity_id=o.identity_id AND m.nick=o.nick"
                    + " AND m.ident=o.ident AND m.host=o.host AND m.account=o.account)"
                    + " AND NOT EXISTS(SELECT 1 FROM masks m WHERE m.identity_id=o.identity_id"
                    + " AND (m.nick<>o.nick OR m.ident<>o.ident OR m.host<>o.host OR m.account<>o.account))"
                    + " AND NOT EXISTS(SELECT 1 FROM accounts k WHERE k.identity_id=o.identity_id)"
                    + " AND NOT EXISTS(SELECT 1 FROM identity_sessions s WHERE s.identity_id=o.identity_id AND s.account<>'')"
                    + " AND NOT EXISTS(SELECT 1 FROM recognition_keys k WHERE k.identity_id=o.identity_id AND k.blocked<>0)"
                    + " AND NOT EXISTS(SELECT 1 FROM identity_links k WHERE k.left_id=o.identity_id)"
                    + " AND NOT EXISTS(SELECT 1 FROM identity_links k WHERE k.right_id=o.identity_id)");
            db.execSQL("CREATE INDEX duplicate_group ON duplicate_candidates(network,mapping,nick,ident,host,last_seen,identity_id)");
            db.execSQL("CREATE TEMP TABLE duplicate_map AS SELECT c.identity_id AS old_id,"
                    + " (SELECT n.identity_id FROM duplicate_candidates n WHERE n.network=c.network AND n.mapping=c.mapping"
                    + " AND n.nick=c.nick AND n.ident=c.ident AND n.host=c.host"
                    + " ORDER BY n.last_seen DESC,n.identity_id LIMIT 1) AS new_id FROM duplicate_candidates c");
            db.execSQL("DELETE FROM duplicate_map WHERE old_id=new_id");
            try(Cursor rows=db.rawQuery("SELECT old_id,new_id FROM duplicate_map ORDER BY old_id",null)) {
                while(rows.moveToNext()) {
                    long old=rows.getLong(0), target=rows.getLong(1);
                    mergeDatedRows(db,"recognition_keys","kind,p1,p2,p3",old,target);
                    mergeDatedRows(db,"identity_aliases","nick",old,target);
                    db.execSQL("INSERT OR IGNORE INTO recognition_dates(identity_id,first_seen,last_seen)"
                            + " SELECT ?,first_seen,last_seen FROM recognition_dates WHERE identity_id=?",new Object[]{target,old});
                    db.execSQL("UPDATE recognition_dates SET first_seen=min(first_seen,coalesce((SELECT first_seen FROM recognition_dates WHERE identity_id=?),first_seen)),"
                            + "last_seen=max(last_seen,coalesce((SELECT last_seen FROM recognition_dates WHERE identity_id=?),last_seen)) WHERE identity_id=?",
                            new Object[]{old,old,target});
                    db.execSQL("INSERT OR IGNORE INTO identity_session_events(identity_id,at,kind,before_nick,after_nick,account)"
                            + " SELECT ?,at,kind,before_nick,after_nick,account FROM identity_session_events WHERE identity_id=?",new Object[]{target,old});
                    db.execSQL("UPDATE identities SET first_seen=min(first_seen,(SELECT first_seen FROM identities WHERE id=?)),"
                            + "last_seen=max(last_seen,(SELECT last_seen FROM identities WHERE id=?)) WHERE id=?",new Object[]{old,old,target});
                    db.execSQL("UPDATE masks SET first_seen=min(first_seen,coalesce((SELECT min(first_seen) FROM masks m WHERE m.identity_id=?"
                            + " AND m.nick=masks.nick AND m.ident=masks.ident AND m.host=masks.host AND m.account=masks.account),first_seen))"
                            + " WHERE identity_id=?",new Object[]{old,target});
                    db.delete("identities","id=?",new String[]{str(old)});
                }
            }
            db.execSQL("DROP TABLE duplicate_map");
            db.execSQL("DROP TABLE duplicate_candidates");
        }

        // All table and column names are fixed internal literals.
        private void mergeDatedRows(SQLiteDatabase db,String table,String columns,long old,long target) {
            db.execSQL("INSERT OR IGNORE INTO "+table+"(identity_id,"+columns+",first_seen,last_seen)"
                    + " SELECT ?,"+columns+",first_seen,last_seen FROM "+table+" WHERE identity_id=?",new Object[]{target,old});
            String match="s.identity_id=?";
            for(String col:columns.split(","))match+=" AND s."+col+"="+table+"."+col;
            db.execSQL("UPDATE "+table+" SET first_seen=min(first_seen,coalesce((SELECT s.first_seen FROM "+table+" s WHERE "+match+"),first_seen)),"
                    + "last_seen=max(last_seen,coalesce((SELECT s.last_seen FROM "+table+" s WHERE "+match+"),last_seen)) WHERE identity_id=?",
                    new Object[]{old,old,target});
        }
    }
}
