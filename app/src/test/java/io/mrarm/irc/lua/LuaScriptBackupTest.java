package io.mrarm.irc.lua;

import android.app.Application;
import android.util.AtomicFile;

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
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static org.junit.Assert.*;

/** Backup archives can preserve source code, but never active Lua permissions. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class LuaScriptBackupTest {
    @Test public void restoresUserSourceAndServerAssociationsButRequiresFreshConsent() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();

        String id = "ca1d439a-bfde-4cc4-b8c7-5bcbd0eddf8a";
        byte[] source = "tiarca.on('message', function(e) tiarca.log(e.nick) end)"
                .getBytes(StandardCharsets.UTF_8);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(source);
        StringBuilder encoded = new StringBuilder();
        for (byte b : hash) encoded.append(String.format("%02x", b & 0xff));

        JSONObject script = new JSONObject();
        script.put("id", id);
        script.put("name", "backup-example.lua");
        script.put("sha256", encoded.toString());
        script.put("server", "ad9dfd3d-9d7d-4aeb-b047-a8d3cc673267");
        script.put("servers", new JSONArray()
                .put("ad9dfd3d-9d7d-4aeb-b047-a8d3cc673267")
                .put("2598f719-dfb6-4bad-a69c-ff78cecb9315"));
        script.put("enabled", true);   // A malicious/legacy backup approval.
        script.put("send", true);
        script.put("error", "");
        JSONArray index = new JSONArray();
        index.put(script);

        File archive = File.createTempFile("lua-restore-", ".zip", app.getCacheDir());
        try {
            try (ZipFile zip = new ZipFile(archive)) {
                ZipParameters params = new ZipParameters();
                params.setFileNameInZip("lua_scripts/" + id + ".lua");
                zip.addStream(new ByteArrayInputStream(source), params);
                params.setFileNameInZip("lua_scripts/index.json");
                zip.addStream(new ByteArrayInputStream(
                        index.toString().getBytes(StandardCharsets.UTF_8)), params);
            }
            try (ZipFile zip = new ZipFile(archive)) {
                store.restoreFromBackup(zip);
            }
            assertEquals(1, store.list().size());
            LuaScriptStore.Script restored = store.list().get(0);
            assertEquals("backup-example.lua", restored.name);
            assertFalse(restored.enabled);
            assertFalse(restored.allowSend);
            assertEquals(java.util.Arrays.asList("ad9dfd3d-9d7d-4aeb-b047-a8d3cc673267",
                    "2598f719-dfb6-4bad-a69c-ff78cecb9315"), restored.serverIds);
            assertArrayEquals(source, store.sourceBytes(restored));
        } finally {
            store.clearAll();
            archive.delete();
        }
    }

    @Test public void autoModStatisticsRoundTripThroughRealZipBackup() throws Exception {
        Application app=ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class,"instance",null);
        LuaScriptStore store=LuaScriptStore.get(app);
        store.clearAll();
        String id="ca1d439a-bfde-4cc4-b8c7-5bcbd0eddf8a";
        String server="ad9dfd3d-9d7d-4aeb-b047-a8d3cc673267";
        long at=1797100000L;
        byte[] source="tiarca.on('command', function(e) end)".getBytes(StandardCharsets.UTF_8);
        StringBuilder hash=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(source))hash.append(String.format("%02x",b&0xff));
        JSONObject script=new JSONObject();
        script.put("id",id);script.put("name","automod_v4.lua");script.put("sha256",hash.toString());
        script.put("server",server);script.put("enabled",true);script.put("send",true);script.put("error","");
        File initial=File.createTempFile("automod-initial-", ".zip",app.getCacheDir());
        File backup=File.createTempFile("automod-backup-", ".zip",app.getCacheDir());
        try {
            try(ZipFile zip=new ZipFile(initial)) {
                ZipParameters params=new ZipParameters();
                params.setFileNameInZip("lua_scripts/"+id+".lua");
                zip.addStream(new ByteArrayInputStream(source),params);
                params.setFileNameInZip("lua_scripts/index.json");
                zip.addStream(new ByteArrayInputStream(new JSONArray().put(script).toString().getBytes(StandardCharsets.UTF_8)),params);
            }
            try(ZipFile zip=new ZipFile(initial)){store.restoreFromBackup(zip);}
            LuaAutoModStorage db=ReflectionHelpers.getField(store,"autoModStorage");
            // Seed the current SQL format, not a retired live shard write.
            LuaAutoModStatsStorage.record(db.getWritableDatabase(),id,server,"#room",at,1);
            LuaScriptStorage.Snapshot state=db.snapshot(id,server,null,at,false,null,null,null);
            assertTrue(db.commit(id,state.version,java.util.Arrays.asList("store",LuaAutoModConfig.ADD,"#room",
                    "store",LuaAutoModConfig.ALLOW,"acct\tNick"),null));
            try(java.io.OutputStream output=new java.io.FileOutputStream(backup);
                BackupArchive.Writer zip=new BackupArchive.Writer(output,null)){
                store.exportToBackup(zip);
            }
            try(ZipFile zip=new ZipFile(backup)){
                assertNotNull(zip.getFileHeader("lua_scripts/"+id+".stats.bin"));
                assertNotNull(zip.getFileHeader("lua_scripts/"+id+".config.bin"));
            }
            try(ZipFile zip=new ZipFile(backup)){store.restoreFromBackup(zip);}
            assertFalse(store.find(id).enabled);assertFalse(store.find(id).allowStorage);
            LuaScriptStorage.Snapshot report=db.snapshot(id,server,null,at+1,false,null,"mod stats all",null);
            assertTrue(report.pairs().stream().anyMatch(v->v.contains("Avvisi: 1")));
            LuaScriptStorage.Snapshot preferences=db.snapshot(id,server,null,at+1,false,"#room","mod stato","acct");
            java.util.Map<String,String> fields=new java.util.HashMap<>();
            java.util.List<String> pairs=preferences.pairs();
            for(int i=0;i<pairs.size();i+=2)fields.put(pairs.get(i),pairs.get(i+1));
            assertEquals("1",fields.get(LuaAutoModConfig.CHANNEL));
            assertEquals("1",fields.get(LuaAutoModConfig.COUNT));
            assertEquals("1",fields.get(LuaAutoModConfig.EXEMPT));
            assertFalse(fields.containsKey("v4.cfg"));assertFalse(fields.containsKey("v4.allow"));
        } finally {
            store.clearAll();initial.delete();backup.delete();
        }
    }

    @Test public void scriptNamesCannotInjectFakeLocalNotices() {
        assertTrue(LuaScriptStore.validScriptName("my-test.lua"));
        assertTrue(LuaScriptStore.validScriptName("Prova_ù.lua"));
        assertFalse(LuaScriptStore.validScriptName("../other.lua"));
        assertFalse(LuaScriptStore.validScriptName("bad\\name.lua"));
        assertFalse(LuaScriptStore.validScriptName("fake\nNOTICE.lua"));
        assertFalse(LuaScriptStore.validScriptName("fake\rNOTICE.lua"));
        assertFalse(LuaScriptStore.validScriptName("fake\u2028NOTICE.lua"));
        assertFalse(LuaScriptStore.validScriptName("fake\u2029NOTICE.lua"));
        assertFalse(LuaScriptStore.validScriptName("fake\u0000NOTICE.lua"));
    }

    @Test public void deviceTransferRevokesAllLuaConsentButKeepsStorage()
            throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        // Robolectric can give each test a different Application sandbox while
        // LuaScriptStore is a process singleton. Begin with this test's files dir.
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore original = LuaScriptStore.get(app);
        original.clearAll();
        String id = "30f369c3-a99f-4ce1-bd2c-5b5d984b24ab";
        String serverId = "ad9dfd3d-9d7d-4aeb-b047-a8d3cc673267";
        byte[] source = "tiarca.on('command', function(e) end)"
                .getBytes(StandardCharsets.UTF_8);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(source);
        StringBuilder sha256 = new StringBuilder();
        for (byte b : digest)
            sha256.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        JSONObject config = new JSONObject();
        config.put("id", id);
        config.put("name", "transferred.lua");
        config.put("sha256", sha256.toString());
        config.put("server", serverId);
        config.put("servers", new JSONArray()
                .put(serverId).put("2598f719-dfb6-4bad-a69c-ff78cecb9315"));
        config.put("enabled", true);
        config.put("send", true);
        config.put("users", true);
        config.put("moderation", true);
        config.put("storage", true);
        config.put("error", "");

        File directory = new File(app.getFilesDir(), "lua_scripts");
        File marker = new File(app.getNoBackupFilesDir(), "lua_approvals_v1");
        try {
            // Emulate Android restoring ordinary files but not the no-backup
            // consent marker on a new device.
            Files.write(new File(directory, id + ".lua").toPath(), source);
            Files.write(new File(directory, id + ".state.json").toPath(),
                    "{\"counter\":\"23\"}".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(directory, "index.json").toPath(),
                    new JSONArray().put(config).toString()
                            .getBytes(StandardCharsets.UTF_8));
            assertTrue("Expected existing non-backed-up marker", marker.isFile());
            assertTrue("Cannot simulate a new device", marker.delete());
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);

            LuaScriptStore restored = LuaScriptStore.get(app);
            LuaScriptStore.Script script = restored.find(id);
            assertNotNull(script);
            assertFalse(script.enabled);
            assertFalse(script.allowSend);
            assertFalse(script.allowUserInfo);
            assertFalse(script.allowModeration);
            assertFalse(script.allowStorage);
            assertEquals(2, script.serverIds.size());
            assertTrue(script.serverIds.contains("ad9dfd3d-9d7d-4aeb-b047-a8d3cc673267"));
            assertTrue(script.serverIds.contains("2598f719-dfb6-4bad-a69c-ff78cecb9315"));
            assertFalse("Device transfer must not grant execution consent", script.enabled);
            assertEquals("23", restored.storageSnapshot(id).get(1));
            assertTrue(marker.isFile());
        } finally {
            LuaScriptStore.get(app).clearAll();
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        }
    }

    @Test public void removeAndResetRollbackWhenMetadataWriteFails() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();
        String id = "ca1d439a-bfde-4cc4-b8c7-5bcbd0eddf8a";
        byte[] source = "tiarca.on('message', function(e) end)"
                .getBytes(StandardCharsets.UTF_8);
        StringBuilder sha256 = new StringBuilder();
        for (byte item : MessageDigest.getInstance("SHA-256").digest(source))
            sha256.append(String.format(java.util.Locale.ROOT, "%02x", item & 0xff));
        JSONObject entry = new JSONObject();
        entry.put("id", id);
        entry.put("name", "still-present.lua");
        entry.put("sha256", sha256.toString());
        entry.put("server", "");
        entry.put("enabled", false);
        entry.put("send", false);
        entry.put("error", "");
        File archive = File.createTempFile("lua-reset-", ".zip", app.getCacheDir());
        File badParent = File.createTempFile("lua-index-not-directory-",
                ".tmp", app.getCacheDir());
        AtomicFile realIndex = null;
        try {
            try (ZipFile zip = new ZipFile(archive)) {
                ZipParameters params = new ZipParameters();
                params.setFileNameInZip("lua_scripts/" + id + ".lua");
                zip.addStream(new ByteArrayInputStream(source), params);
                params.setFileNameInZip("lua_scripts/index.json");
                zip.addStream(new ByteArrayInputStream(
                        new JSONArray().put(entry).toString()
                                .getBytes(StandardCharsets.UTF_8)), params);
            }
            try (ZipFile zip = new ZipFile(archive)) {
                store.restoreFromBackup(zip);
            }
            assertNotNull(store.find(id));
            realIndex = ReflectionHelpers.getField(store, "index");
            // AtomicFile cannot create its index below a *regular file*.
            // This simulates failure to persist script removal/reset.
            ReflectionHelpers.setField(store, "index",
                    new AtomicFile(new File(badParent, "index.json")));

            try {
                store.remove(id);
                fail("Script removal unexpectedly succeeded");
            } catch (java.io.IOException expected) { }
            assertNotNull("Script must remain in memory after failed removal",
                    store.find(id));
            assertArrayEquals(source, store.sourceBytes(store.find(id)));

            try {
                store.clearAll();
                fail("Script reset unexpectedly succeeded");
            } catch (java.io.IOException expected) { }
            assertEquals("Reset must restore in-memory metadata on failure",
                    1, store.list().size());
            assertNotNull(store.find(id));
        } finally {
            if (realIndex != null) ReflectionHelpers.setField(store, "index", realIndex);
            store.clearAll();
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            archive.delete();
            badParent.delete();
        }
    }

    @Test public void restoresOldBackupWithoutScriptsAsEmptyState() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        LuaScriptStore store = LuaScriptStore.get(app);
        File archive = File.createTempFile("lua-legacy-", ".zip", app.getCacheDir());
        try {
            // A valid ZIP containing an unrelated settings entry.
            try (ZipFile zip = new ZipFile(archive)) {
                ZipParameters p = new ZipParameters();
                p.setFileNameInZip("preferences.json");
                zip.addStream(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)), p);
            }
            try (ZipFile zip = new ZipFile(archive)) {
                store.restoreFromBackup(zip);
            }
            assertTrue(store.list().isEmpty());
        } finally {
            store.clearAll();
            archive.delete();
        }
    }

    private static void writeArchive(File archive, String id, String name, byte[] source)
            throws Exception {
        StringBuilder hash = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(source))
            hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        JSONObject script = new JSONObject();
        script.put("id", id);
        script.put("name", name);
        script.put("sha256", hash.toString());
        try (ZipFile zip = new ZipFile(archive)) {
            ZipParameters params = new ZipParameters();
            params.setFileNameInZip("lua_scripts/" + id + ".lua");
            zip.addStream(new ByteArrayInputStream(source), params);
            params.setFileNameInZip("lua_scripts/" + id + ".state.json");
            zip.addStream(new ByteArrayInputStream("{\"counter\":\"23\"}".getBytes(StandardCharsets.UTF_8)), params);
            params.setFileNameInZip("lua_scripts/index.json");
            zip.addStream(new ByteArrayInputStream(
                    new JSONArray().put(script).toString().getBytes(StandardCharsets.UTF_8)), params);
        }
    }

    @Test public void failedStagingOrPublicationKeepsPreviousSourceAndState() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();
        String id = java.util.UUID.randomUUID().toString();
        byte[] oldSource = "return 1".getBytes(StandardCharsets.UTF_8);
        File old = File.createTempFile("lua-old-", ".zip", app.getCacheDir());
        File incoming = File.createTempFile("lua-new-", ".zip", app.getCacheDir());
        try {
            writeArchive(old, id, "old.lua", oldSource);
            try (ZipFile zip = new ZipFile(old)) { store.restoreFromBackup(zip); }
            writeArchive(incoming, id, "new.lua", "return 2".getBytes(StandardCharsets.UTF_8));
            try (ZipFile zip = new ZipFile(incoming)) {
                ZipParameters params = new ZipParameters();
                params.setFileNameInZip("lua_scripts/" + id + ".state.json");
                zip.addStream(new ByteArrayInputStream("{".getBytes(StandardCharsets.UTF_8)), params);
                try {
                    store.restoreFromBackup(zip);
                    fail("Invalid staged state accepted");
                } catch (java.io.IOException expected) {}
            }
            assertEquals("old.lua", store.find(id).name);
            assertArrayEquals(oldSource, store.sourceBytes(store.find(id)));
            assertEquals("23", store.storageSnapshot(id).get(1));
            assertTrue(incoming.delete());
            writeArchive(incoming, id, "new.lua", "return 2".getBytes(StandardCharsets.UTF_8));
            try (ZipFile zip = new ZipFile(incoming);
                 LuaScriptStore.PreparedRestore prepared = store.prepareRestore(zip)) {
                // Fail publication after the complete replacement has been staged.
                File previous = new File(app.getNoBackupFilesDir(), "lua-restore-previous");
                assertTrue(previous.createNewFile());
                try {
                    store.restorePrepared(prepared);
                    fail("Publication failure accepted");
                } catch (java.io.IOException expected) {
                    assertTrue(previous.isFile());
                } finally {
                    assertTrue(previous.delete());
                }
            }
            assertEquals("old.lua", store.find(id).name);
            assertArrayEquals(oldSource, store.sourceBytes(store.find(id)));
            assertEquals("23", store.storageSnapshot(id).get(1));
            try (ZipFile zip = new ZipFile(incoming)) { store.restoreFromBackup(zip); }
            assertEquals("new.lua", store.find(id).name);
            assertFalse(store.find(id).enabled);
        } finally {
            store.clearAll();
            old.delete();
            incoming.delete();
        }
    }

    @Test public void startupRecoversDirectoryAfterInterruptedFirstRename() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();
        String id = java.util.UUID.randomUUID().toString();
        byte[] source = "return 3".getBytes(StandardCharsets.UTF_8);
        File archive = File.createTempFile("lua-recovery-", ".zip", app.getCacheDir());
        try {
            writeArchive(archive, id, "recover.lua", source);
            try (ZipFile zip = new ZipFile(archive)) { store.restoreFromBackup(zip); }
            LuaAutoModStorage autoMod = ReflectionHelpers.getField(store, "autoModStorage");
            autoMod.close();
            File current = new File(app.getFilesDir(), "lua_scripts");
            File previous = new File(app.getNoBackupFilesDir(), "lua-restore-previous");
            Files.move(current.toPath(), previous.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            LuaScriptStore recovered = LuaScriptStore.get(app);
            assertFalse(previous.exists());
            assertArrayEquals(source, recovered.sourceBytes(recovered.find(id)));
            assertEquals("23", recovered.storageSnapshot(id).get(1));
            assertFalse(recovered.find(id).enabled);
        } finally {
            LuaScriptStore.get(app).clearAll();
            archive.delete();
        }
    }
}
