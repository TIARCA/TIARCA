package io.mrarm.irc.lua;

import android.app.Application;
import androidx.test.core.app.ApplicationProvider;

import net.lingala.zip4j.ZipFile;
import io.mrarm.irc.util.BackupArchive;
import net.lingala.zip4j.model.ZipParameters;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class LuaScriptStorageTest {
    private static final String ID = "1f1a37a1-b5be-44ef-a47d-2ba9980985cb";

    private static LuaAutoModStorage open(File dir) {
        return new LuaAutoModStorage(ApplicationProvider.getApplicationContext(),dir,new LuaScriptStorage(dir));
    }

    private static Map<String,String> readDisk(File dir) throws IOException {
        LuaAutoModStorage db=open(dir);
        try { return db.snapshot(ID).copyValues(); }
        finally { db.close(); }
    }

    private static void apply(LuaAutoModStorage db,String id,String op,String key,String value) throws IOException {
        db.applyBatch(id,db.snapshot(id).version,java.util.Arrays.asList(op,key,value),null);
    }

    private static void exportState(LuaAutoModStorage db,File dir,File file) throws IOException {
        try(java.io.OutputStream output=new java.io.FileOutputStream(file);
            BackupArchive.Writer zip=new BackupArchive.Writer(output,null)){
            new LuaScriptStorage(dir).exportValues(zip,ID,db.snapshot(ID).copyValues());
        }
    }

    @Test public void keysAndQuotaAreBoundedAndSurviveNewInstance() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-persist-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaAutoModStorage first=open(dir);
        first.remove(ID);
        try {
            assertFalse(LuaScriptStorage.validKey("../bad"));
            assertFalse(LuaScriptStorage.validKey("some/key"));
            assertFalse(LuaScriptStorage.validKey(""));
            assertFalse(LuaScriptStorage.validValue(""));
            assertFalse(LuaScriptStorage.validValue("x".repeat(8193)));
            assertTrue(LuaScriptStorage.validValue("x".repeat(8192)));
            apply(first,ID, "store", "count", "1");
            apply(first,ID, "store", "other", "value");
            Map<String, String> restored = readDisk(dir);
            assertEquals("1", restored.get("count"));
            assertEquals("value", restored.get("other"));
            String largeAutoModConfig = "v1;" + "x".repeat(7000);
            apply(first,ID, "store", "automod.server-one", largeAutoModConfig);
            assertEquals(largeAutoModConfig,
                    readDisk(dir).get("automod.server-one"));
            apply(first,ID, "erase", "automod.server-one", "1");
            apply(first,ID, "erase", "count", "1");
            assertFalse(readDisk(dir).containsKey("count"));
            try {
                apply(first,ID, "store", "../escape", "x");
                fail("Path-like key accepted");
            } catch (IOException expected) { }
            try {
                apply(first,ID, "store", "too_long", "Z".repeat(8193));
                fail("Oversized value accepted");
            } catch (IOException expected) { }
            assertEquals("value", readDisk(dir).get("other"));
            for (int i = 0; i < 31; i++)
                apply(first,ID, "store", "key" + i, "v");
            try {
                apply(first,ID, "store", "key_overflow", "v");
                fail("Key count exceeded");
            } catch (IOException expected) { }
        } finally {
            first.remove(ID);first.close();
        }
        assertTrue(readDisk(dir).isEmpty());
    }

    @Test public void legacyOrdinaryStateMigratesOnceWithoutInterpretingAutoModKeys() throws Exception {
        Application app=ApplicationProvider.getApplicationContext();
        File dir=new File(app.getCacheDir(),"lua-generic-migrate-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        File old=new File(dir,ID+".state.json");
        java.nio.file.Files.write(old.toPath(),LuaScriptStorage.encode(
                Collections.singletonMap("v4.stat0","ordinary data")));
        LuaAutoModStorage db=open(dir);
        try {
            assertEquals("ordinary data",db.snapshot(ID).copyValues().get("v4.stat0"));
            assertFalse(old.exists());
            apply(db,ID,"store","counter","2");
            java.nio.file.Files.write(old.toPath(),LuaScriptStorage.encode(
                    Collections.singletonMap("counter","stale")));
            db.close();
            assertEquals("2",db.snapshot(ID).copyValues().get("counter"));
            assertEquals("ordinary data",db.snapshot(ID).copyValues().get("v4.stat0"));
            assertFalse(old.exists());
            try(android.database.Cursor c=db.getReadableDatabase().rawQuery(
                    "SELECT count(*) FROM stats_invalid WHERE script=?",new String[]{ID})) {
                assertTrue(c.moveToFirst());
                assertEquals(0,c.getInt(0));
            }
        }finally{db.remove(ID);db.close();}
    }

    @Test public void escapedStateUsesRawQuotaAndSurvivesBackup() throws Exception {
        Application app=ApplicationProvider.getApplicationContext();
        File dir=new File(app.getCacheDir(),"lua-escaped-storage-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        LuaAutoModStorage storage=open(dir);
        File backup=File.createTempFile("lua-escaped-",".zip",app.getCacheDir());
        try {
            String escaped=String.valueOf((char)1).repeat(8192);
            for(int i=0;i<5;i++)apply(storage,ID,"store","key"+i,escaped);
            assertFalse(new File(dir,ID+".state.json").exists());
            Map<String,String> before=readDisk(dir);
            assertTrue(LuaScriptStorage.encode(before).length>160*1024);
            assertEquals(5,before.size());
            assertEquals(escaped,before.get("key4"));
            exportState(storage,dir,backup);
            storage.remove(ID);
            try(ZipFile zip=new ZipFile(backup)) {
                storage.restorePortable(ID,new LuaScriptStorage(dir).inspectBackup(new BackupArchive(zip),ID),false);
            }
            assertEquals(before,readDisk(dir));
            // The raw total quota still applies, irrespective of representation.
            for(int i=5;i<15;i++)apply(storage,ID,"store","key"+i,escaped);
            try {
                apply(storage,ID,"store","key15",escaped);
                fail("Raw total quota exceeded");
            } catch(IOException expected) { }
            assertEquals(15,readDisk(dir).size());
        } finally {storage.remove(ID);storage.close();backup.delete();}
    }

    @Test public void allNetworkSettingsFitAndSurvivePortableStorageBackup()
            throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-automod-maximum-persistence-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaAutoModStorage storage=open(dir);
        storage.remove(ID);
        File backup = File.createTempFile("lua-automod-config-", ".zip", app.getCacheDir());
        try {
            String value = "v1;" + "a".repeat(5800);
            for (int network = 0; network < 16; network++) {
                String key = "automod." +
                        String.format(java.util.Locale.ROOT, "00000000-0000-0000-0000-%012d",
                                network);
                apply(storage,ID, "store", key, value);
                apply(storage,ID, "store", "amst." + key.substring(8),
                        "v1;0;0;0;0");
            }
            assertEquals(32, storage.snapshot(ID).copyValues().size());
            assertEquals(value, storage.snapshot(ID).copyValues().get(
                    "automod.00000000-0000-0000-0000-000000000000"));
            exportState(storage,dir,backup);
            storage.remove(ID);
            try (ZipFile zip = new ZipFile(backup)) {
                Map<String,String> state = new LuaScriptStorage(dir).inspectBackup(new BackupArchive(zip), ID);
                assertEquals(32,state.size());
                storage.restorePortable(ID,state,false);
            }
            Map<String, String> restored = storage.snapshot(ID).copyValues();
            assertEquals(32, restored.size());
            for (int i = 0; i < 16; i++) {
                String uuid = String.format(java.util.Locale.ROOT,
                        "00000000-0000-0000-0000-%012d", i);
                assertEquals(value, restored.get("automod." + uuid));
                assertEquals("v1;0;0;0;0", restored.get("amst." + uuid));
            }
        } finally {
            storage.remove(ID);storage.close();
            backup.delete();
        }
    }

    @Test public void backupRestoresStateButRevokesStorageAndAllOtherConsent()
            throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();
        String source = "tiarca.on('command', function(e) tiarca.log(e.text) end)";
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hash = new StringBuilder();
        for (byte b : sha) hash.append(String.format(java.util.Locale.ROOT,
                "%02x", b & 0xff));
        JSONObject json = new JSONObject();
        json.put("id", ID);
        json.put("name", "persist.lua");
        json.put("sha256", hash.toString());
        json.put("server", "ef05b1d1-4fb3-4c13-ad82-2f0d3baaa898");
        json.put("enabled", true);
        json.put("send", true);
        json.put("users", true);
        json.put("moderation", true);
        json.put("storage", true);
        JSONArray index = new JSONArray().put(json);
        File file = File.createTempFile("lua-storage-", ".zip", app.getCacheDir());
        File roundTrip = File.createTempFile("lua-roundtrip-", ".zip", app.getCacheDir());
        File corrupt = File.createTempFile("lua-corrupt-", ".zip", app.getCacheDir());
        try {
            try (ZipFile zip = new ZipFile(file)) {
                ZipParameters p = new ZipParameters();
                p.setFileNameInZip("lua_scripts/" + ID + ".lua");
                zip.addStream(new ByteArrayInputStream(bytes), p);
                p.setFileNameInZip("lua_scripts/" + ID + ".state.json");
                zip.addStream(new ByteArrayInputStream(
                        "{\"counter\":\"17\"}".getBytes(StandardCharsets.UTF_8)), p);
                p.setFileNameInZip("lua_scripts/index.json");
                zip.addStream(new ByteArrayInputStream(
                        index.toString().getBytes(StandardCharsets.UTF_8)), p);
            }
            try (ZipFile zip = new ZipFile(file)) {
                store.restoreFromBackup(zip);
            }
            LuaScriptStore.Script script = store.find(ID);
            assertNotNull(script);
            assertFalse(script.enabled);
            assertFalse(script.allowStorage);
            assertFalse(script.allowSend);
            assertFalse(script.allowUserInfo);
            assertFalse(script.allowModeration);
            assertEquals(java.util.Collections.singletonList(
                    "ef05b1d1-4fb3-4c13-ad82-2f0d3baaa898"), script.serverIds);
            assertEquals("17", store.storageSnapshot(ID).get(1));
            // A malformed state in an archive must not erase valid scripts
            // before its integrity has been checked.
            try (ZipFile zip = new ZipFile(corrupt)) {
                ZipParameters p = new ZipParameters();
                p.setFileNameInZip("lua_scripts/" + ID + ".lua");
                zip.addStream(new ByteArrayInputStream(bytes), p);
                p.setFileNameInZip("lua_scripts/" + ID + ".state.json");
                zip.addStream(new ByteArrayInputStream(
                        "{\"bad/key\":\"x\"}".getBytes(StandardCharsets.UTF_8)), p);
                p.setFileNameInZip("lua_scripts/index.json");
                zip.addStream(new ByteArrayInputStream(
                        index.toString().getBytes(StandardCharsets.UTF_8)), p);
            }
            try (ZipFile zip = new ZipFile(corrupt)) {
                store.restoreFromBackup(zip);
                fail("Invalid storage should reject entire restore");
            } catch (IOException expected) { }
            assertNotNull("Existing source must survive a bad backup", store.find(ID));
            assertEquals("17", store.storageSnapshot(ID).get(1));

            try (java.io.OutputStream output=new java.io.FileOutputStream(roundTrip);
                 BackupArchive.Writer zip=new BackupArchive.Writer(output,null)) {
                store.exportToBackup(zip);
            }
            store.clearAll();
            try (ZipFile zip = new ZipFile(roundTrip)) {
                store.restoreFromBackup(zip);
            }
            assertEquals("17", store.storageSnapshot(ID).get(1));
            assertFalse(store.find(ID).allowStorage);
            store.remove(ID);
            assertTrue(store.storageSnapshot(ID).isEmpty());
        } finally {
            store.clearAll();
            file.delete();
            roundTrip.delete();
            corrupt.delete();
        }
    }

    @Test public void scriptOutputIsLocalAndBounded() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();
        try {
            // Unknown scripts cannot create UI output.
            store.recordOutput(ID, "Title", "Alice\nBob", true);
            assertNull(store.latestOutput(ID));
        } finally {
            store.clearAll();
        }
    }

    @Test public void storageBatchAcceptsFullRuntimeActionBudget() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-action-budget-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaAutoModStorage storage=open(dir);
        storage.remove(ID);
        try {
            ArrayList<String> actions = new ArrayList<>();
            for (int i = 1; i < LuaDiagnosticService.MAX_ACTIONS; i++) {
                Collections.addAll(actions, "log", "", "diagnostic");
            }
            Collections.addAll(actions, "store", "count", "1");
            LuaScriptStorage.Snapshot committed =
                    storage.applyBatch(ID, storage.snapshot(ID).version, actions,null);
            assertEquals(Collections.singletonMap("count", "1"),
                    readDisk(dir));

            Collections.addAll(actions, "store", "count", "2");
            try {
                storage.applyBatch(ID, committed.version, actions,null);
                fail("Batch above the runtime action budget committed");
            } catch (IOException expected) {
                assertEquals("Invalid Lua storage transaction", expected.getMessage());
            }
            assertSame(committed, storage.snapshot(ID));
            assertEquals("1", readDisk(dir).get("count"));
        } finally {
            storage.remove(ID);storage.close();
        }
    }

    @Test public void revisionsAreCachedAndOnlyChangeAfterSuccessfulAtomicBatch() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-revision-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaAutoModStorage storage=open(dir);
        storage.remove(ID);
        try {
            LuaScriptStorage.Snapshot empty = storage.snapshot(ID);
            for (int i = 0; i < 1000; i++) assertSame(empty, storage.snapshot(ID));
            LuaScriptStorage.Snapshot first = storage.applyBatch(ID, empty.version,
                    java.util.Arrays.asList("store", "count", "1", "store", "level", "2"),null);
            assertTrue(first.version > empty.version);
            assertEquals("2", readDisk(dir).get("level"));
            assertSame(first, storage.applyBatch(ID, first.version,
                    java.util.Arrays.asList("store", "count", "1", "erase", "missing", "1"),null));
            try {
                storage.applyBatch(ID, first.version, java.util.Arrays.asList(
                        "store", "count", "2", "store", "bad/key", "x"),null);
                fail("Invalid batch committed");
            } catch (IOException expected) { }
            assertSame(first, storage.snapshot(ID));
            assertEquals("1", readDisk(dir).get("count"));
            try {
                storage.applyBatch(ID, empty.version,
                        java.util.Arrays.asList("store", "count", "9"),null);
                fail("Stale revision accepted");
            } catch (IOException expected) { }
            assertEquals("1", storage.snapshot(ID).copyValues().get("count"));
            storage.restorePortable(ID,Collections.singletonMap("count","17"),false);
            assertTrue(storage.snapshot(ID).version > first.version);
            assertEquals("17", storage.snapshot(ID).copyValues().get("count"));
            storage.remove(ID);
            assertTrue(storage.snapshot(ID).copyValues().isEmpty());
            assertTrue(storage.snapshot(ID).version > first.version);
        } finally { storage.remove(ID);storage.close(); }
    }
}
