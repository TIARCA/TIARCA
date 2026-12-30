package io.mrarm.irc.identity;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Validate an untrusted export completely before it can replace the live archive. */
public final class IdentityArchiveImport {
    private static final long MAX_BYTES=2L*1024*1024*1024;
    private static final Object CONNECTION_GATE=new Object();
    private static boolean importing;
    private IdentityArchiveImport() {}
    public static final class PrivateHistoryConflict extends IOException {
        public PrivateHistoryConflict(String message) {super(message);}
    }
    public static Object connectionGate() {return CONNECTION_GATE;}
    public static boolean importing() {synchronized(CONNECTION_GATE){return importing;}}
    public static boolean begin() {synchronized(CONNECTION_GATE){
        if(importing)return false;importing=true;return true;
    }}
    public static void end() {synchronized(CONNECTION_GATE){importing=false;}}
    public static void discard(File file) {if(file!=null)SQLiteDatabase.deleteDatabase(file);}


    public static File prepare(Context context,Uri uri) throws IOException {
        if(uri==null||!"content".equals(uri.getScheme()))throw new IOException("Invalid archive URI");
        InputStream input=context.getContentResolver().openInputStream(uri);
        if(input==null)throw new IOException("Unable to read archive");
        try(InputStream raw=input) {return prepare(context,raw);}
    }

    static File prepare(Context context,InputStream raw) throws IOException {
        File file=File.createTempFile("identity-import-", ".db",context.getNoBackupFilesDir());
        boolean ok=false;
        try {
            try(ZipInputStream zip=new ZipInputStream(raw);FileOutputStream out=new FileOutputStream(file)) {
                ZipEntry entry=zip.getNextEntry();
                if(entry==null||entry.isDirectory()||!"identity.sqlite".equals(entry.getName()))
                    throw new IOException("Invalid identity archive contents");
                byte[] buffer=new byte[32768];long total=0;int count;
                while((count=zip.read(buffer))!=-1) {
                    total+=count;if(total>MAX_BYTES)throw new IOException("Identity archive is too large");
                    out.write(buffer,0,count);
                }
                zip.closeEntry();
                if(zip.getNextEntry()!=null)throw new IOException("Unexpected archive entry");
                out.getFD().sync();
            }
            validate(file,true);
            migrateV22(file);
            validate(file);
            ok=true;return file;
        } finally {if(!ok)discard(file);}
    }

    public static void validate(File file) throws IOException {
        validate(file,false);
    }

    private static void validate(File file,boolean allowV22) throws IOException {
        if(file==null||!file.isFile()||file.length()==0||file.length()>MAX_BYTES)
            throw new IOException("Invalid identity archive file");
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            int version=db.getVersion();
            if(version!=IdentityArchive.SCHEMA_VERSION&&!(allowV22&&version>=22&&version<IdentityArchive.SCHEMA_VERSION))
                throw new IOException("Unsupported identity archive version");
            try(Cursor c=db.rawQuery("PRAGMA quick_check",null)) {
                if(!c.moveToFirst()||!"ok".equalsIgnoreCase(c.getString(0))||c.moveToNext())
                    throw new IOException("Identity archive integrity check failed");
            }
            try(Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)) {
                if(c.moveToFirst())throw new IOException("Identity archive references are invalid");
            }
            String expectedView=("CREATE VIEW key_parameters AS SELECT identity_id,kind,p1,p2,p3,last_seen,"
                    +"CASE WHEN kind=1 THEN 3 WHEN kind=7 THEN 2 WHEN kind<7 THEN 0 ELSE 1 END field,"
                    +"CASE WHEN kind<7 THEN p2 ELSE p1 END atom FROM recognition_keys UNION ALL SELECT "
                    +"identity_id,kind,p1,p2,p3,last_seen,CASE WHEN kind IN(3,7) THEN 1 WHEN kind IN(4,8) "
                    +"THEN 4 WHEN kind IN(5,9) THEN 5 ELSE 6 END,CASE WHEN kind<7 THEN p3 ELSE p2 END "
                    +"FROM recognition_keys WHERE kind<>1").replaceAll("\\s+","").toLowerCase(java.util.Locale.ROOT);
            boolean foundView=false;
            try(Cursor c=db.rawQuery("SELECT type,name,sql FROM sqlite_master WHERE type IN ('trigger','view')",null)) {
                while(c.moveToNext()) {
                    String type=c.getString(0),name=c.getString(1),sql=c.getString(2);
                    if(!"view".equals(type)||!"key_parameters".equals(name)||sql==null||foundView
                            ||!expectedView.equals(sql.replaceAll("\\s+","").toLowerCase(java.util.Locale.ROOT)))
                        throw new IOException("Unexpected identity archive schema");
                    foundView=true;
                }
            }
            if(!foundView)throw new IOException("Missing identity archive view");
            String[] queries={
                "SELECT id,value FROM atoms LIMIT 0",
                "SELECT id,network,first_seen,last_seen FROM identities LIMIT 0",
                "SELECT identity_id,mapping,nick,ident,host,account,account_key,last_seen FROM observed_nodes LIMIT 0",
                "SELECT id,network,mapping,ident,host FROM technical_masks LIMIT 0",
                "SELECT identity_id,nick,mask_id,nick_key,account_key,first_seen,last_seen FROM identity_aliases LIMIT 0",
                "SELECT identity_id,kind,p1,p2,p3,blocked,first_seen,last_seen FROM recognition_keys LIMIT 0",
                "SELECT left_id,right_id,kind,blocked,first_seen,last_seen FROM identity_links LIMIT 0",
                "SELECT identity_id,field,atom FROM parameter_blocks LIMIT 0",
                "SELECT identity_id,field,atom FROM key_parameters LIMIT 0",
                "SELECT id,network,mapping,account,first_seen,last_seen FROM account_anchors LIMIT 0",
                "SELECT server,identity_id FROM private_history_pins LIMIT 0",
                "SELECT server,account_id FROM private_account_pins LIMIT 0",
                "SELECT server,session,owner FROM private_session_links LIMIT 0",
                "SELECT mask_id,nick,account,first_seen,last_seen FROM unassigned_observations LIMIT 0",
                "SELECT name,seq FROM sqlite_sequence LIMIT 0"};
            for(String query:queries)try(Cursor ignored=db.rawQuery(query,null)){ignored.getColumnCount();}
            if(version>=24)try(Cursor ignored=db.rawQuery(
                    "SELECT identity_id,real_name,first_seen,last_seen FROM identity_real_names LIMIT 0",null)) {
                ignored.getColumnCount();
            }
            if(version>=23) {
                try(Cursor ignored=db.rawQuery("SELECT id,network,mapping,account,first_seen,last_seen FROM archived_account_anchors LIMIT 0",null)) {
                    ignored.getColumnCount();
                }
                try(Cursor overlap=db.rawQuery("SELECT 1 FROM archived_account_anchors a JOIN account_anchors b ON a.id=b.id LIMIT 1",null)) {
                    if(overlap.moveToFirst())throw new IOException("Duplicate account identity in archive");
                }
                try(Cursor invalid=db.rawQuery("SELECT 1 FROM archived_account_anchors WHERE id<=0 OR id=9223372036854775807 LIMIT 1",null)) {
                    if(invalid.moveToFirst())throw new IOException("Invalid archived account identity");
                }
            }
            String instance;
            try(Cursor c=db.rawQuery("SELECT instance,account_pins_ready FROM identity_metadata WHERE id=1",null)) {
                if(!c.moveToFirst())throw new IOException("Missing archive identity");
                instance=c.getString(0);
                try {
                    if(!UUID.fromString(instance).toString().equalsIgnoreCase(instance))
                        throw new IllegalArgumentException("Noncanonical identity");
                } catch(RuntimeException invalid) {throw new IOException("Invalid archive identity",invalid);}
                if(c.moveToNext())throw new IOException("Duplicate archive identity");
            }
            try(Cursor c=db.rawQuery("SELECT session,owner FROM private_session_links",null)) {
                while(c.moveToNext()) {
                    String session=c.getString(0),owner=c.getString(1);
                    if(session==null||!session.startsWith("session/")||session.length()==8||owner==null)
                        throw new IOException("Invalid private session link");
                    String node=instance+"/node/",account=instance+"/account/";
                    String prefix=owner.startsWith(node)?node:owner.startsWith(account)?account:null;
                    if(prefix==null)throw new IOException("Private session uses another archive");
                    try {if(Long.parseLong(owner.substring(prefix.length()))<=0)throw new NumberFormatException();}
                    catch(NumberFormatException error) {throw new IOException("Invalid private session owner",error);}
                }
            }
        } catch(android.database.SQLException error) {
            throw new IOException("Unable to read identity archive",error);
        }
    }

    private static void migrateV22(File file) throws IOException {
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,
                SQLiteDatabase.OPEN_READWRITE|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            int version=db.getVersion();
            if(version<22||version>=IdentityArchive.SCHEMA_VERSION)return;
            db.beginTransaction();
            try {
                if(version==22)IdentityArchive.migrateAliasHistory(db);
                db.execSQL("CREATE TABLE IF NOT EXISTS identity_real_names(identity_id INTEGER NOT NULL REFERENCES identities(id) ON DELETE CASCADE,"
                        +"real_name INTEGER NOT NULL REFERENCES atoms(id),first_seen INTEGER NOT NULL,last_seen INTEGER NOT NULL,"
                        +"PRIMARY KEY(identity_id,real_name)) WITHOUT ROWID");
                db.execSQL("CREATE INDEX IF NOT EXISTS identity_real_name_expiry ON identity_real_names(last_seen)");
                db.setVersion(IdentityArchive.SCHEMA_VERSION);
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
            if(db.isWriteAheadLoggingEnabled())db.disableWriteAheadLogging();
        } catch(android.database.SQLException error) {
            throw new IOException("Unable to migrate identity archive",error);
        }
    }
}
