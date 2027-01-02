package io.mrarm.irc.identity;

import android.database.sqlite.SQLiteDatabase;

/** Native IEv2 archive schema. */
public final class IdentityArchiveV2Schema {
    /** IEv2.1 NETWORK namespace format; version 1 used endpoint-derived network names. */
    public static final int VERSION = 2;
    public static final int VALUE_NICK = 1;
    public static final int VALUE_IDENT = 2;
    public static final int VALUE_HOST = 3;
    public static final int VALUE_ACCOUNT = 4;
    public static final int VALUE_REALNAME = 5;
    public static final int VALUE_PROVIDER = 6;
    public static final int VALUE_IP1 = 7;

    private IdentityArchiveV2Schema() {}

    static void create(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_metadata(id INTEGER PRIMARY KEY CHECK(id=1),"
                +"instance TEXT NOT NULL,format_version INTEGER NOT NULL CHECK(format_version="+VERSION+"))");
        db.execSQL("INSERT OR IGNORE INTO ie2_metadata(id,instance,format_version) VALUES(1,?,"+VERSION+")",
                new Object[]{java.util.UUID.randomUUID().toString()});
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_networks(id INTEGER PRIMARY KEY,name TEXT NOT NULL UNIQUE CHECK(length(name)>0))");
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_identities(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "network_id INTEGER NOT NULL REFERENCES ie2_networks(id) ON DELETE CASCADE,UNIQUE(network_id,id))");
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_atoms(id INTEGER PRIMARY KEY,value TEXT NOT NULL UNIQUE)");
        // Keep zero distinct from the legacy dictionary's ordinary empty-string atom.
        db.execSQL("INSERT OR IGNORE INTO ie2_atoms(id,value) VALUES(0,char(1))");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS ie2_atoms_keep_zero BEFORE DELETE ON ie2_atoms WHEN OLD.id=0 "
                + "BEGIN SELECT RAISE(ABORT,'identity atom zero is reserved'); END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS ie2_atoms_keep_zero_value BEFORE UPDATE ON ie2_atoms WHEN OLD.id=0 "
                + "BEGIN SELECT RAISE(ABORT,'identity atom zero is reserved'); END");
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_recognition_keys(network_id INTEGER NOT NULL REFERENCES ie2_networks(id) ON DELETE CASCADE,"
                + "kind INTEGER NOT NULL CHECK(kind IN(1,3,4,5,7,8,9)),p1 INTEGER NOT NULL REFERENCES ie2_atoms(id),"
                + "p2 INTEGER NOT NULL REFERENCES ie2_atoms(id),p3 INTEGER NOT NULL REFERENCES ie2_atoms(id),"
                + "identity_id INTEGER NOT NULL, last_seen INTEGER NOT NULL CHECK(last_seen>=0),"
                + "CHECK(p1>0 AND p2>0 AND ((kind IN(1,7,8,9) AND p3=0) OR (kind IN(3,4,5) AND p3>0))),"
                + "PRIMARY KEY(network_id,kind,p1,p2,p3),"
                + "FOREIGN KEY(identity_id,network_id) REFERENCES ie2_identities(id,network_id) ON DELETE CASCADE) WITHOUT ROWID");
        db.execSQL("CREATE INDEX IF NOT EXISTS ie2_recognition_identity ON ie2_recognition_keys(identity_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS ie2_recognition_expiry ON ie2_recognition_keys(last_seen)");
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_identity_values(identity_id INTEGER NOT NULL REFERENCES ie2_identities(id) ON DELETE CASCADE,"
                + "type INTEGER NOT NULL CHECK(type IN(1,2,3,4,5,6,7)),value_id INTEGER NOT NULL REFERENCES ie2_atoms(id),"
                + "last_seen INTEGER NOT NULL CHECK(last_seen>=0),CHECK(value_id>0),"
                + "PRIMARY KEY(identity_id,type,value_id)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX IF NOT EXISTS ie2_values_expiry ON ie2_identity_values(last_seen)");
        // The journal and cleanup queue preserve canonical owner resolution and PVT correctness.
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_merge_journal(absorbed_identity_id INTEGER PRIMARY KEY CHECK(absorbed_identity_id>0),"
                +"survivor_identity_id INTEGER NOT NULL REFERENCES ie2_identities(id) ON DELETE CASCADE,"
                +"CHECK(absorbed_identity_id<>survivor_identity_id)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX IF NOT EXISTS ie2_merge_survivor ON ie2_merge_journal(survivor_identity_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_pending_pvt_cleanup(owner TEXT PRIMARY KEY NOT NULL) WITHOUT ROWID");
        db.execSQL("CREATE TABLE IF NOT EXISTS ie2_session_owners(server TEXT NOT NULL,session TEXT NOT NULL,owner TEXT NOT NULL,"
                +"PRIMARY KEY(server,session)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX IF NOT EXISTS ie2_session_owner_lookup ON ie2_session_owners(owner)");
    }
}
