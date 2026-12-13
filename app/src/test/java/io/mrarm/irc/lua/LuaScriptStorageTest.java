package io.mrarm.irc.lua;

import android.app.Application;
import androidx.test.core.app.ApplicationProvider;

import net.lingala.zip4j.ZipFile;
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

    @Test public void keysAndQuotaAreBoundedAndSurviveNewInstance() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-persist-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaScriptStorage first = new LuaScriptStorage(dir);
        first.delete(ID);
        try {
            assertFalse(LuaScriptStorage.validKey("../bad"));
            assertFalse(LuaScriptStorage.validKey("some/key"));
            assertFalse(LuaScriptStorage.validKey(""));
            assertFalse(LuaScriptStorage.validValue(""));
            assertFalse(LuaScriptStorage.validValue("x".repeat(8193)));
            assertTrue(LuaScriptStorage.validValue("x".repeat(8192)));
            first.apply(ID, "store", "count", "1");
            first.apply(ID, "store", "other", "value");
            Map<String, String> restored = new LuaScriptStorage(dir).read(ID);
            assertEquals("1", restored.get("count"));
            assertEquals("value", restored.get("other"));
            String largeAutoModConfig = "v1;" + "x".repeat(7000);
            first.apply(ID, "store", "automod.server-one", largeAutoModConfig);
            assertEquals(largeAutoModConfig,
                    new LuaScriptStorage(dir).read(ID).get("automod.server-one"));
            first.apply(ID, "erase", "automod.server-one", "1");
            first.apply(ID, "erase", "count", "1");
            assertFalse(new LuaScriptStorage(dir).read(ID).containsKey("count"));
            try {
                first.apply(ID, "store", "../escape", "x");
                fail("Path-like key accepted");
            } catch (IOException expected) { }
            try {
                first.apply(ID, "store", "too_long", "Z".repeat(8193));
                fail("Oversized value accepted");
            } catch (IOException expected) { }
            assertEquals("value", new LuaScriptStorage(dir).read(ID).get("other"));
            for (int i = 0; i < 31; i++)
                first.apply(ID, "store", "key" + i, "v");
            try {
                first.apply(ID, "store", "key_overflow", "v");
                fail("Key count exceeded");
            } catch (IOException expected) { }
        } finally {
            first.delete(ID);
        }
        assertTrue(new LuaScriptStorage(dir).read(ID).isEmpty());
    }

    @Test public void escapedStateUsesRawQuotaAndSurvivesBackup() throws Exception {
        Application app=ApplicationProvider.getApplicationContext();
        File dir=new File(app.getCacheDir(),"lua-escaped-storage-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        LuaScriptStorage storage=new LuaScriptStorage(dir);
        File backup=File.createTempFile("lua-escaped-",".zip",app.getCacheDir());
        try {
            String escaped=String.valueOf((char)1).repeat(8192);
            for(int i=0;i<5;i++)storage.apply(ID,"store","key"+i,escaped);
            assertTrue(new File(dir,ID+".state.json").length()>160*1024);
            Map<String,String> before=new LuaScriptStorage(dir).read(ID);
            assertEquals(5,before.size());
            assertEquals(escaped,before.get("key4"));
            try(ZipFile zip=new ZipFile(backup)) {
                storage.export(zip,new ZipParameters(),ID);
            }
            storage.delete(ID);
            try(ZipFile zip=new ZipFile(backup)) {
                storage.restoreValidated(ID,storage.inspectBackup(zip,ID));
            }
            assertEquals(before,new LuaScriptStorage(dir).read(ID));
            // The raw total quota still applies, irrespective of representation.
            for(int i=5;i<15;i++)storage.apply(ID,"store","key"+i,escaped);
            try {
                storage.apply(ID,"store","key15",escaped);
                fail("Raw total quota exceeded");
            } catch(IOException expected) { }
            assertEquals(15,new LuaScriptStorage(dir).read(ID).size());
        } finally {storage.delete(ID);dir.delete();backup.delete();}
    }

    @Test public void allNetworkSettingsFitAndSurvivePortableStorageBackup()
            throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-automod-maximum-persistence-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaScriptStorage storage = new LuaScriptStorage(dir);
        storage.delete(ID);
        File backup = File.createTempFile("lua-automod-config-", ".zip", app.getCacheDir());
        try {
            String value = "v1;" + "a".repeat(5800);
            for (int network = 0; network < 16; network++) {
                String key = "automod." +
                        String.format(java.util.Locale.ROOT, "00000000-0000-0000-0000-%012d",
                                network);
                storage.apply(ID, "store", key, value);
                storage.apply(ID, "store", "amst." + key.substring(8),
                        "v1;0;0;0;0");
            }
            assertEquals(32, storage.read(ID).size());
            assertEquals(value, storage.read(ID).get(
                    "automod.00000000-0000-0000-0000-000000000000"));
            try (ZipFile zip = new ZipFile(backup)) {
                storage.export(zip, new ZipParameters(), ID);
            }
            storage.delete(ID);
            try (ZipFile zip = new ZipFile(backup)) {
                byte[] state = storage.inspectBackup(zip, ID);
                assertNotNull(state);
                storage.restoreValidated(ID, state);
            }
            Map<String, String> restored = storage.read(ID);
            assertEquals(32, restored.size());
            for (int i = 0; i < 16; i++) {
                String uuid = String.format(java.util.Locale.ROOT,
                        "00000000-0000-0000-0000-%012d", i);
                assertEquals(value, restored.get("automod." + uuid));
                assertEquals("v1;0;0;0;0", restored.get("amst." + uuid));
            }
        } finally {
            storage.delete(ID);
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
            assertTrue(script.serverIds.isEmpty());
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

            try (ZipFile zip = new ZipFile(roundTrip)) {
                store.exportToBackup(zip, new ZipParameters());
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
        LuaScriptStorage storage = new LuaScriptStorage(dir);
        storage.delete(ID);
        try {
            ArrayList<String> actions = new ArrayList<>();
            for (int i = 1; i < LuaDiagnosticService.MAX_ACTIONS; i++) {
                Collections.addAll(actions, "log", "", "diagnostic");
            }
            Collections.addAll(actions, "store", "count", "1");
            LuaScriptStorage.Snapshot committed =
                    storage.applyBatch(ID, storage.snapshot(ID).version, actions);
            assertEquals(Collections.singletonMap("count", "1"),
                    new LuaScriptStorage(dir).read(ID));

            Collections.addAll(actions, "store", "count", "2");
            try {
                storage.applyBatch(ID, committed.version, actions);
                fail("Batch above the runtime action budget committed");
            } catch (IOException expected) {
                assertEquals("Invalid Lua storage transaction", expected.getMessage());
            }
            assertSame(committed, storage.snapshot(ID));
            assertEquals("1", new LuaScriptStorage(dir).read(ID).get("count"));
        } finally {
            storage.delete(ID);
        }
    }

    @Test public void revisionsAreCachedAndOnlyChangeAfterSuccessfulAtomicBatch() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        File dir = new File(app.getCacheDir(), "lua-revision-test");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        LuaScriptStorage storage = new LuaScriptStorage(dir);
        storage.delete(ID);
        try {
            LuaScriptStorage.Snapshot empty = storage.snapshot(ID);
            for (int i = 0; i < 1000; i++) assertSame(empty, storage.snapshot(ID));
            LuaScriptStorage.Snapshot first = storage.applyBatch(ID, empty.version,
                    java.util.Arrays.asList("store", "count", "1", "store", "level", "2"));
            assertTrue(first.version > empty.version);
            assertEquals("2", new LuaScriptStorage(dir).read(ID).get("level"));
            assertSame(first, storage.applyBatch(ID, first.version,
                    java.util.Arrays.asList("store", "count", "1", "erase", "missing", "1")));
            try {
                storage.applyBatch(ID, first.version, java.util.Arrays.asList(
                        "store", "count", "2", "store", "bad/key", "x"));
                fail("Invalid batch committed");
            } catch (IOException expected) { }
            assertSame(first, storage.snapshot(ID));
            assertEquals("1", new LuaScriptStorage(dir).read(ID).get("count"));
            try {
                storage.applyBatch(ID, empty.version,
                        java.util.Arrays.asList("store", "count", "9"));
                fail("Stale revision accepted");
            } catch (IOException expected) { }
            assertEquals("1", storage.read(ID).get("count"));
            storage.restoreValidated(ID, "{\"count\":\"17\"}".getBytes(StandardCharsets.UTF_8));
            assertTrue(storage.snapshot(ID).version > first.version);
            assertEquals("17", storage.read(ID).get("count"));
            storage.delete(ID);
            assertTrue(storage.read(ID).isEmpty());
            assertTrue(storage.snapshot(ID).version > first.version);
        } finally { storage.delete(ID); }
    }
}
