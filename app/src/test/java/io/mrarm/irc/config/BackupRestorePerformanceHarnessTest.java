package io.mrarm.irc.config;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.Assume;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import net.lingala.zip4j.ZipFile;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Opt-in large synthetic backup benchmark; run one size at a time with BACKUP02_SCALE_MB. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class BackupRestorePerformanceHarnessTest {
    private static final long MIB=1024L*1024L;
    private static final int SERVERS=10;
    private static final int MESSAGE_BYTES=1024;
    private Context context;
    private final List<String> rows=new ArrayList<>();
    private final List<String> progressEvents=new ArrayList<>();

    @Test public void baselineOrFinalRestoreMatrix() throws Exception {
        String configuredScale=System.getenv("BACKUP02_SCALE_MB");
        Assume.assumeTrue("Set BACKUP02_SCALE_MB to run this opt-in benchmark",configuredScale!=null);
        context=ApplicationProvider.getApplicationContext();
        int scale=Integer.parseInt(configuredScale);
        if(!Arrays.asList(5,50,250,500).contains(scale))throw new IllegalArgumentException("Unsupported benchmark scale");
        ServerConfigManager manager=ServerConfigManager.getInstance(context);
        manager.deleteAllServers(true);
        File work=Files.createTempDirectory(context.getCacheDir().toPath(),"backup02-fixture-").toFile();
        List<ServerConfigData> servers=new ArrayList<>();
        long target=(long)scale*MIB;
        // Robolectric's SQLite page layout for these one-message pages measured
        // about 4.7 KiB per synthetic row in the calibration run. Set row count
        // from that observed layout, then record the actual expanded byte total.
        long rowCount=Math.max(SERVERS,(target/(MESSAGE_BYTES+3710)));
        long perServer=(rowCount+SERVERS-1)/SERVERS;
        for(int serverIndex=0;serverIndex<SERVERS;serverIndex++) {
            ServerConfigData server=new ServerConfigData();server.uuid=UUID.nameUUIDFromBytes(
                    ("backup02-profile-"+serverIndex).getBytes(StandardCharsets.UTF_8));
            server.name=String.format(Locale.ROOT,"Synthetic profile %02d",serverIndex);
            server.address="irc.invalid";server.port=6697;server.ssl=true;
            manager.saveServer(server);servers.add(server);
            File dir=manager.getServerChatLogDir(server.uuid);if(!dir.isDirectory()&&!dir.mkdirs())throw new java.io.IOException("Cannot create fixture history dir");
            createHistory(new File(dir,"messages-history.db"),serverIndex,perServer);
        }
        long expected=perServer*SERVERS;
        List<String> expectedHashes=new ArrayList<>();
        for(ServerConfigData server:servers)expectedHashes.add(historyHash(new File(
                manager.getServerChatLogDir(server.uuid),"messages-history.db")));
        long expanded=0;for(ServerConfigData server:servers)
            expanded+=new File(manager.getServerChatLogDir(server.uuid),"messages-history.db").length();
        long historyDbBytes=expanded;

        java.util.Set<String> categories=new java.util.LinkedHashSet<>(Arrays.asList("servers","public"));
        File plain=new File(work,"backup-plain.zip"),encrypted=new File(work,"backup-encrypted.zip");
        BackupManager.setPerformanceObserver(this::recordPhase);
        BackupManager.setProgressListener(progressEvents::add);
        try {
            for(int export=0;export<3;export++) {
                rows.clear();long start=System.nanoTime();BackupManager.createBackup(context,plain,null,categories);
                long archiveExpanded=zipExpanded(plain,null);
                row("export",scale,export,"plain","total",elapsed(start),plain.length(),archiveExpanded,
                        historyDbBytes,expected,0,expected,0);
                for(String phase:rows)System.err.println(phase);
            }
            long archiveExpanded=zipExpanded(plain,null);
            for(int export=0;export<3;export++) {
                rows.clear();long encryptedStart=System.nanoTime();
                BackupManager.createBackup(context,encrypted,"backup02-synthetic-password",categories);
                long encryptedExpanded=zipExpanded(encrypted,"backup02-synthetic-password");
                row("export",scale,export,"encrypted","total",elapsed(encryptedStart),encrypted.length(),encryptedExpanded,
                        historyDbBytes,expected,0,0,0);
                if(encryptedExpanded!=archiveExpanded)throw new AssertionError("Encrypted/plain payload differs");
            }

            for(String mode:Arrays.asList("plain","encrypted")) {
                File backup=mode.equals("plain")?plain:encrypted;
                String password=mode.equals("plain")?null:"backup02-synthetic-password";
                for(int repetition=0;repetition<3;repetition++) {
                    manager.deleteAllServers(true);
                    beginObservation();
                    rows.clear();progressEvents.clear();long start=System.nanoTime();
                    BackupManager.restoreBackup(context,backup,password,categories);
                    long cleanMs=elapsed(start);long actual=countMessages(manager.getServers());
                    assertEquals("clean restore row count",expected,actual);
                    if(repetition==0)for(int i=0;i<SERVERS;i++)assertEquals(expectedHashes.get(i),
                            historyHash(new File(manager.getServerChatLogDir(servers.get(i).uuid),"messages-history.db")));
                    row("restore",scale,repetition,mode,"clean",cleanMs,backup.length(),archiveExpanded,
                            historyDbBytes,expected,0,actual,expected-actual);
                    emitPhases(scale,repetition,mode,"clean",backup,archiveExpanded,historyDbBytes,expected,0,actual);
                    assertTrue(progressEvents.contains("restore.validate"));
                    assertTrue(progressEvents.contains("restore.prepare"));
                    assertTrue(progressEvents.contains("restore.recovery"));
                    assertTrue(progressEvents.contains("restore.apply"));
                    assertTrue(progressEvents.contains("restore.public"));

                    // This Cloud runner cannot safely keep a 500 MiB staged
                    // payload, a full live history copy and the mandatory
                    // recovery snapshot at once. Keep the clean-install
                    // measurements at that scale; smaller scales exercise
                    // overlap and repeat semantics in full.
                    if(scale>=500&&!Boolean.parseBoolean(System.getenv("BACKUP02_FULL_500")))continue;

                    deleteHalf(manager.getServers());long partialBefore=countMessages(manager.getServers());
                    beginObservation();
                    long overlapStart=System.nanoTime();rows.clear();
                    BackupManager.restoreBackup(context,backup,password,categories);
                    long overlapMs=elapsed(overlapStart);actual=countMessages(manager.getServers());
                    assertEquals("partial-overlap restore row count",expected,actual);
                    if(repetition==0)for(int i=0;i<SERVERS;i++)assertEquals(expectedHashes.get(i),
                            historyHash(new File(manager.getServerChatLogDir(servers.get(i).uuid),"messages-history.db")));
                    row("restore",scale,repetition,mode,"partial-overlap",overlapMs,backup.length(),archiveExpanded,
                            historyDbBytes,expected,partialBefore,actual-partialBefore,expected-(actual-partialBefore));
                    emitPhases(scale,repetition,mode,"partial-overlap",backup,archiveExpanded,historyDbBytes,
                            expected,partialBefore,actual);

                    long repeatedBefore=countMessages(manager.getServers());beginObservation();
                    long repeatedStart=System.nanoTime();rows.clear();
                    BackupManager.restoreBackup(context,backup,password,categories);
                    long repeatedMs=elapsed(repeatedStart);actual=countMessages(manager.getServers());
                    assertEquals("repeat restore must not duplicate rows",expected,actual);
                    row("restore",scale,repetition,mode,"repeat",repeatedMs,backup.length(),archiveExpanded,
                            historyDbBytes,expected,repeatedBefore,actual-repeatedBefore,expected-(actual-repeatedBefore));
                    emitPhases(scale,repetition,mode,"repeat",backup,archiveExpanded,historyDbBytes,
                            expected,repeatedBefore,actual);
                }
            }
        } finally {
            BackupManager.setPerformanceObserver(null);
            BackupManager.setProgressListener(null);
            manager.deleteAllServers(true);
            deleteTree(work);
        }
    }

    private void recordPhase(String phase,long durationMs,long bytes,long items) {
        rows.add(phase+"\t"+durationMs+"\t"+bytes+"\t"+items);
        if(initialFree>0)minFree=Math.min(minFree,context.getNoBackupFilesDir().getUsableSpace());
    }
    private long initialFree,minFree;
    private void beginObservation(){initialFree=context.getNoBackupFilesDir().getUsableSpace();minFree=initialFree;}
    private void emitPhases(int scale,int repetition,String mode,String scenario,File backup,
                            long archiveExpanded,long historyBytes,long expected,long before,long actual) {
        long integrityPasses=rows.stream().filter(event->event.startsWith("restore.archive_integrity\t")).count();
        assertEquals("a restore must fully validate its open archive once",1,integrityPasses);
        for(String event:rows) {
            String[] parts=event.split("\t");
            row("phase",scale,repetition,mode,scenario+"/"+parts[0],Long.parseLong(parts[1]),backup.length(),
                    archiveExpanded,historyBytes,expected,before,actual-before,expected-(actual-before));
        }
    }
    private void row(String kind,int scale,int repetition,String mode,String scenario,long durationMs,
                     long archiveBytes,long archiveExpanded,long historyBytes,long expected,
                     long before,long written,long duplicate) {
        long used=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
        long free=context.getNoBackupFilesDir().getUsableSpace();
        if(initialFree>0)minFree=Math.min(minFree,free);
        // SQLiteMessageStorageFile.mergeStreams issues ATTACH, BEGIN,
        // conflict SELECT, two INSERT..SELECT statements, COMMIT and DETACH
        // for each public-only profile in this fixture.
        String value=kind+"\t"+scale+"\t"+repetition+"\t"+mode+"\t"+scenario+"\t"+durationMs+
                "\t"+archiveBytes+"\t"+archiveExpanded+"\t"+historyBytes+"\t"+SERVERS+"\t"+SERVERS+
                "\t"+expected+"\t"+before+"\t"+written+"\t"+duplicate+"\t"+used+
                "\t"+Runtime.getRuntime().maxMemory()+"\t"+free+"\t"+initialFree+"\t"+minFree+
                "\t"+Math.max(0,initialFree-minFree)+"\t"+(kind.equals("restore")?SERVERS*7:0)+
                "\t"+(kind.equals("restore")?SERVERS:0);
        System.err.println("BACKUP02\t"+value);
        String target=System.getenv("BACKUP02_RESULTS_FILE");
        if(target!=null&&!target.isEmpty())try {
            File file=new File(target);File parent=file.getParentFile();if(parent!=null)parent.mkdirs();
            boolean header=!file.isFile()||file.length()==0;
            try(FileOutputStream output=new FileOutputStream(file,true)) {
                if(header)output.write("kind\tscale_mib\trepetition\tencryption\tscenario\tduration_ms\tzip_bytes\tarchive_uncompressed_bytes\thistory_db_bytes\tprofile_count\thistory_db_count\trows_source\trows_before\trows_written\trows_duplicate\tjvm_used_bytes\tjvm_max_bytes\tspace_available_bytes\tspace_at_restore_start_bytes\tspace_low_water_bytes\tspace_delta_observed_bytes\tmerge_sql_statement_estimate\tmerge_transactions\n".getBytes(StandardCharsets.UTF_8));
                output.write((value+"\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch(java.io.IOException error){throw new RuntimeException(error);}
    }

    private static long zipExpanded(File file,String password) throws Exception {
        long size=0;
        try(ZipFile zip=new ZipFile(file,password==null?null:password.toCharArray())) {
            for(net.lingala.zip4j.model.FileHeader header:zip.getFileHeaders())if(!header.isDirectory())size+=header.getUncompressedSize();
        }
        return size;
    }

    private static long elapsed(long start){return (System.nanoTime()-start)/1_000_000L;}
    private static void createHistory(File file,int server,long count) throws Exception {
        SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,null);
        db.execSQL("CREATE TABLE tiarca_history (stream TEXT COLLATE NOCASE NOT NULL,day INTEGER NOT NULL,_id INTEGER NOT NULL,sender_data TEXT,sender_uuid BLOB,date INTEGER,text TEXT,type INTEGER,extra TEXT,private_owner TEXT NOT NULL,PRIMARY KEY(stream,day,_id)) WITHOUT ROWID");
        db.execSQL("CREATE INDEX tiarca_history_private ON tiarca_history(private_owner,day,_id) WHERE stream='p' AND type<>-1");
        db.execSQL("CREATE TABLE tiarca_private_peers(day INTEGER NOT NULL,owner TEXT NOT NULL,nick TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(day,owner)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE history_imports(day INTEGER PRIMARY KEY,fingerprint TEXT NOT NULL)");db.setVersion(5);
        SQLiteStatement insert=db.compileStatement("INSERT INTO tiarca_history(stream,day,_id,sender_data,sender_uuid,date,text,type,extra,private_owner) VALUES('c:#benchmark',20270101,?,?,NULL,?,?,0,NULL,'')");
        Random random=new Random(0x4241434b555000L+server);
        db.beginTransaction();
        try {
            for(int i=1;i<=count;i++) {
                byte[] noise=new byte[MESSAGE_BYTES-24];random.nextBytes(noise);
                String body=String.format(Locale.ROOT,"%08d:",i)+java.util.Base64.getEncoder().withoutPadding().encodeToString(noise);
                insert.clearBindings();insert.bindLong(1,i);insert.bindString(2,"peer"+server);
                insert.bindLong(3,1767225600000L+i);insert.bindString(4,body);insert.executeInsert();
            }
            db.setTransactionSuccessful();
        } finally {insert.close();db.endTransaction();db.close();}
    }
    private static long countMessages(List<ServerConfigData> servers) {
        long result=0;
        for(ServerConfigData server:servers)try(SQLiteDatabase db=SQLiteDatabase.openDatabase(
                new File(ServerConfigManager.getInstance(ApplicationProvider.getApplicationContext())
                        .getServerChatLogDir(server.uuid),"messages-history.db").getPath(),null,SQLiteDatabase.OPEN_READONLY);
                Cursor c=db.rawQuery("SELECT count(*) FROM tiarca_history WHERE stream LIKE 'c:%'",null)) {
            if(c.moveToFirst())result+=c.getLong(0);
        }
        return result;
    }
    private static void deleteHalf(List<ServerConfigData> servers) throws Exception {
        for(ServerConfigData server:servers)try(SQLiteDatabase db=SQLiteDatabase.openDatabase(
                new File(ServerConfigManager.getInstance(ApplicationProvider.getApplicationContext())
                        .getServerChatLogDir(server.uuid),"messages-history.db").getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            db.delete("tiarca_history","stream LIKE 'c:%' AND (_id % 2)=0",null);
        }
    }
    private static String historyHash(File file) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor c=db.rawQuery("SELECT stream,day,_id,sender_data,date,text,type,extra,private_owner FROM tiarca_history ORDER BY stream,day,_id",null)) {
            while(c.moveToNext())for(int i=0;i<c.getColumnCount();i++) {
                String value=c.isNull(i)?"<null>":c.getString(i);
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
                digest.update((byte)(bytes.length>>>24));digest.update((byte)(bytes.length>>>16));
                digest.update((byte)(bytes.length>>>8));digest.update((byte)bytes.length);digest.update(bytes);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }
    private static void deleteTree(File file) {
        File[] children=file.listFiles();if(children!=null)for(File child:children)deleteTree(child);
        if(file.exists())file.delete();
    }
}
