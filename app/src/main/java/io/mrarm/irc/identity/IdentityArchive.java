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
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        for (Observation o : observations) invalidate(o.identityId);
        maintain(System.currentTimeMillis(), false);
        return true;
    }

    private long atom(SQLiteDatabase db, Map<String, Long> batch, String value) {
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

    /** Account evidence survives ordinary technical-observation expiration. No automatic merging. */
    public synchronized List<Long> findAccount(String network, String account, int offset, int limit) {
        network = value(network,256,true);
        account = value(account,64,true);
        if ("*".equals(account) || "0".equals(account) || offset < 0 || limit < 1 || limit > BATCH_LIMIT)
            throw new IllegalArgumentException("Invalid account query");
        if (!file.exists()) return Collections.emptyList();
        List<Long> ids = new ArrayList<>();
        try (Cursor c = store.getReadableDatabase().rawQuery("SELECT x.identity_id FROM accounts x"
                + " JOIN atoms a ON a.id=x.account JOIN identities t ON t.id=x.identity_id"
                + " WHERE t.network=? AND a.value=? ORDER BY x.identity_id LIMIT ? OFFSET ?",
                new String[]{network,account,Integer.toString(limit),Integer.toString(offset)})) {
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
            db.execSQL("DELETE FROM identities WHERE last_seen < ?"
                    + " AND id NOT IN (SELECT identity_id FROM masks)"
                    + " AND id NOT IN (SELECT identity_id FROM accounts)",new Object[]{cutoff});
            db.execSQL("DELETE FROM atoms WHERE id NOT IN (SELECT nick FROM masks UNION SELECT ident FROM masks"
                    + " UNION SELECT host FROM masks UNION SELECT account FROM masks UNION SELECT account FROM accounts)");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        // Freed pages are reused by SQLite; no expensive VACUUM on the IRC/UI thread.
        clearCache();
        lastPrune = now;
    }

    public synchronized void close() {
        store.close();
        clearCache();
        lastPrune = 0;
    }

    /** Clear the derived archive, not chat history or Lua state. */
    public synchronized boolean clear() {
        close();
        SQLiteDatabase.deleteDatabase(file);
        boolean removed = !file.exists() && !new File(file.getPath()+"-wal").exists()
                && !new File(file.getPath()+"-shm").exists() && !new File(file.getPath()+"-journal").exists();
        if (!removed) Log.w("IdentityArchive","Archive deletion failed");
        return removed;
    }

    private static final class Store extends SQLiteOpenHelper {
        Store(Context context, String path) { super(context,path,null,1); }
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
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("Unsupported identity archive migration");
        }
    }
}
