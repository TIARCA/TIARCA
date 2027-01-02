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

/** Validate an untrusted, native IEv2 export before it can replace the live archive. */
public final class IdentityArchiveImport {
    private static final long MAX_BYTES=2L*1024*1024*1024;
    private static final Object CONNECTION_GATE=new Object();
    private static boolean importing;
    private static final String ENTRY="identity-v2.sqlite";
    private static final String[] TABLES={"ie2_metadata","ie2_networks","ie2_identities","ie2_atoms",
            "ie2_recognition_keys","ie2_identity_values","ie2_merge_journal","ie2_pending_pvt_cleanup","ie2_session_owners"};
    private IdentityArchiveImport() {}
    public static final class PrivateHistoryConflict extends IOException {
        private final String reasonCode;
        public PrivateHistoryConflict(String message) {this("PRIVATE_HISTORY_CONFLICT",message);}
        public PrivateHistoryConflict(String reasonCode,String message) {
            super(message);this.reasonCode=reasonCode;
        }
        public String reasonCode(){return reasonCode;}
    }
    public static Object connectionGate() {return CONNECTION_GATE;}
    public static boolean importing() {synchronized(CONNECTION_GATE){return importing;}}
    public static boolean begin() {synchronized(CONNECTION_GATE){if(importing)return false;importing=true;return true;}}
    public static void end() {synchronized(CONNECTION_GATE){importing=false;}}
    public static void discard(File file) {if(file!=null)SQLiteDatabase.deleteDatabase(file);}

    public static File prepare(Context context,Uri uri) throws IOException {
        if(uri==null||!"content".equals(uri.getScheme()))throw new IOException("Invalid archive URI");
        InputStream input=context.getContentResolver().openInputStream(uri);
        if(input==null)throw new IOException("Unable to read archive");
        try(InputStream raw=input){return prepare(context,raw);}
    }

    static File prepare(Context context,InputStream raw) throws IOException {
        File file=File.createTempFile("identity-import-", ".db",context.getNoBackupFilesDir());
        boolean ok=false;
        try {
            try(ZipInputStream zip=new ZipInputStream(raw);FileOutputStream out=new FileOutputStream(file)) {
                ZipEntry entry=zip.getNextEntry();
                if(entry==null||entry.isDirectory())throw new IOException("Invalid identity archive contents");
                if("identity.sqlite".equals(entry.getName()))
                    throw new IOException("Legacy Identity Archive exports are incompatible with IEv2");
                if(!ENTRY.equals(entry.getName()))throw new IOException("Invalid IEv2 archive contents");
                byte[] buffer=new byte[32768];long total=0;int count;
                while((count=zip.read(buffer))!=-1){total+=count;if(total>MAX_BYTES)throw new IOException("Identity archive is too large");out.write(buffer,0,count);}
                zip.closeEntry();if(zip.getNextEntry()!=null)throw new IOException("Unexpected archive entry");out.getFD().sync();
            }
            validate(file);ok=true;return file;
        } finally {if(!ok)discard(file);}
    }

    public static void validate(File file) throws IOException {
        if(file==null||!file.isFile()||file.length()==0||file.length()>MAX_BYTES)
            throw new IOException("Invalid identity archive file");
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            if(db.getVersion()!=IdentityArchiveV2Schema.VERSION) {
                if(db.getVersion()==1)
                    throw new IOException("This IEv2 archive uses endpoint-derived network namespaces and is incompatible with IEv2.1");
                throw new IOException("Unsupported IEv2.1 archive version");
            }
            try(Cursor c=db.rawQuery("PRAGMA quick_check",null)) {
                if(!c.moveToFirst()||!"ok".equalsIgnoreCase(c.getString(0))||c.moveToNext())throw new IOException("Identity archive integrity check failed");
            }
            try(Cursor c=db.rawQuery("PRAGMA foreign_key_check",null)){if(c.moveToFirst())throw new IOException("Identity archive references are invalid");}
            java.util.Set<String> tables=new java.util.HashSet<>();
            try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'",null)) {
                while(c.moveToNext())tables.add(c.getString(0));
            }
            tables.remove("android_metadata");
            if(!tables.equals(new java.util.HashSet<>(java.util.Arrays.asList(TABLES))))
                throw new IOException("Unexpected IEv2 archive schema: "+tables);
            java.util.Set<String> triggers=new java.util.HashSet<>();
            try(Cursor c=db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger'",null)){while(c.moveToNext())triggers.add(c.getString(0));}
            if(!triggers.equals(new java.util.HashSet<>(java.util.Arrays.asList("ie2_atoms_keep_zero","ie2_atoms_keep_zero_value")))
                    ||exists(db,"SELECT 1 FROM sqlite_master WHERE type='view' LIMIT 1"))
                throw new IOException("Unexpected IEv2 archive objects");
            try(SQLiteDatabase expected=SQLiteDatabase.create(null)) {
                IdentityArchiveV2Schema.create(expected);
                if(!schemaSignature(db).equals(schemaSignature(expected)))
                    throw new IOException("IEv2 archive schema definition does not match this format version");
            }
            String instance;
            try(Cursor c=db.rawQuery("SELECT instance,format_version FROM ie2_metadata WHERE id=1",null)) {
                if(!c.moveToFirst()||c.getInt(1)!=IdentityArchiveV2Schema.VERSION)throw new IOException("Missing IEv2 archive identity");
                instance=c.getString(0);
                if(c.moveToNext())throw new IOException("Duplicate IEv2 archive identity");
                try{if(!UUID.fromString(instance).toString().equalsIgnoreCase(instance))throw new IllegalArgumentException();}
                catch(RuntimeException invalid){throw new IOException("Invalid IEv2 archive identity",invalid);}
            }
            String[] invalid={
                    "SELECT 1 FROM ie2_identities i LEFT JOIN ie2_networks n ON n.id=i.network_id WHERE n.id IS NULL OR i.id<=0 LIMIT 1",
                    "SELECT 1 FROM ie2_recognition_keys WHERE last_seen<0 OR identity_id<=0 LIMIT 1",
                    "SELECT 1 FROM ie2_identity_values WHERE last_seen<0 OR identity_id<=0 OR value_id<=0 LIMIT 1",
                    "SELECT 1 FROM ie2_merge_journal WHERE absorbed_identity_id<=0 OR survivor_identity_id<=0 OR absorbed_identity_id=survivor_identity_id LIMIT 1",
                    "SELECT 1 FROM ie2_pending_pvt_cleanup WHERE owner='' LIMIT 1"};
            for(String query:invalid)if(exists(db,query))throw new IOException("Invalid IEv2 archive references");
            try(Cursor c=db.rawQuery("SELECT owner FROM ie2_pending_pvt_cleanup",null)) {
                while(c.moveToNext()){
                    String owner=c.getString(0);
                    if(owner==null||owner.startsWith(instance+"/identity/")||owner.startsWith("session/"))continue;
                    throw new IOException("IEv2 archive contains a foreign owner reference");
                }
            }
            try(Cursor c=db.rawQuery("SELECT session,owner FROM ie2_session_owners",null)) {
                while(c.moveToNext())if(!c.getString(0).startsWith("session/")||!c.getString(1).startsWith(instance+"/identity/"))
                    throw new IOException("IEv2 archive contains a noncanonical session owner");
            }
        } catch(android.database.SQLException error){throw new IOException("Unable to read IEv2 archive",error);}
    }

    private static boolean exists(SQLiteDatabase db,String query) {
        try(Cursor c=db.rawQuery(query,null)){return c.moveToFirst();}
    }

    private static java.util.Map<String,String> schemaSignature(SQLiteDatabase db) {
        java.util.Map<String,String> signature=new java.util.TreeMap<>();
        try(Cursor c=db.rawQuery("SELECT type,name,sql FROM sqlite_master WHERE type IN('table','index','trigger','view') "
                +"AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata'",null)) {
            while(c.moveToNext()) {
                String key=c.getString(0)+":"+c.getString(1),sql=c.getString(2);
                signature.put(key,sql==null?"":sql.replaceAll("\\s+","").toLowerCase(java.util.Locale.ROOT));
            }
        }
        return signature;
    }
}
