package io.mrarm.irc.lua;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;

import static org.junit.Assert.*;

/**
 * Simulates replacement of an app process while leaving its private app data
 * intact, as a normal installed-APK update does. Not a physical install test.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class LuaAppUpgradeTest {
    private static final String NETWORK = "2598f719-dfb6-4bad-a69c-ff78cecb9315";
    private static final String SECOND_NETWORK = "22d1fa48-7d17-4cab-a34c-88d63cd9885a";
    private static final String MULTI = "33f369c3-a99f-4ce1-bd2c-5b5d984b24ab";
    private static final String ON = "31f369c3-a99f-4ce1-bd2c-5b5d984b24ab";
    private static final String OFF = "32f369c3-a99f-4ce1-bd2c-5b5d984b24ab";

    private static JSONObject script(String id, byte[] source, boolean enabled)
            throws Exception {
        StringBuilder hash = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(source))
            hash.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        JSONObject item = new JSONObject();
        item.put("id", id);
        item.put("name", enabled ? "active.lua" : "inactive.lua");
        item.put("sha256", hash.toString());
        item.put("server", enabled ? NETWORK : "");
        item.put("enabled", enabled);
        item.put("send", false);
        item.put("users", false);
        item.put("moderation", false);
        item.put("storage", enabled);
        item.put("error", "");
        return item;
    }

    @Test public void sourceUpdatePreservesIdPermissionsAndStorageAcrossRestart() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore initial = LuaScriptStore.get(app);
        initial.clearAll();
        File directory = new File(app.getFilesDir(), "lua_scripts");
        byte[] oldCode = "return 1".getBytes(StandardCharsets.UTF_8);
        byte[] newCode = "return 2".getBytes(StandardCharsets.UTF_8);
        try {
            JSONObject entry = script(ON, oldCode, true);
            entry.put("servers", new JSONArray().put(NETWORK).put(SECOND_NETWORK));
            entry.put("send", true);
            entry.put("users", true);
            entry.put("moderation", true);
            Files.write(new File(directory, ON + ".lua").toPath(), oldCode);
            Files.write(new File(directory, ON + ".state.json").toPath(),
                    "{\"counter\":\"42\"}".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(directory, "index.json").toPath(),
                    new JSONArray().put(entry).toString().getBytes(StandardCharsets.UTF_8));
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            LuaScriptStore store = LuaScriptStore.get(app);
            LuaScriptStore.Script before = store.find(ON);
            assertSame(before,store.ingressPolicy(ON));
            try {
                store.updateSource(before, new LuaScriptStore.SourceDocument("bad.lua", new byte[]{0}));
                fail("Invalid source accepted");
            } catch (java.io.IOException expected) {
                assertArrayEquals(oldCode, store.sourceBytes(before));
            }
            LuaScriptStore.Script after = store.updateSource(before,
                    new LuaScriptStore.SourceDocument("new.lua", newCode));
            assertEquals(before.id, after.id);
            assertSame(after,store.ingressPolicy(ON));
            assertFalse(LuaScriptPolicyEpochs.same(before,store.ingressPolicy(ON)));
            assertEquals(before.name, after.name);
            assertEquals(before.serverIds, after.serverIds);
            assertTrue(after.enabled && after.allowSend && after.allowUserInfo &&
                    after.allowModeration && after.allowStorage);
            assertArrayEquals(newCode, store.sourceBytes(after));
            JSONArray saved=new JSONArray(new String(Files.readAllBytes(
                    new File(directory,"index.json").toPath()),StandardCharsets.UTF_8));
            JSONObject persisted=saved.getJSONObject(0);
            assertFalse("No duplicate single-network field in modern metadata",persisted.has("server"));
            assertEquals(NETWORK,persisted.getJSONArray("servers").getString(0));
            assertEquals(SECOND_NETWORK,persisted.getJSONArray("servers").getString(1));
            assertEquals(2,persisted.getJSONArray("servers").length());
            assertEquals("42", store.storageSnapshot(ON).get(1));
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            LuaScriptStore restarted = LuaScriptStore.get(app);
            assertArrayEquals(newCode, restarted.sourceBytes(restarted.find(ON)));
            assertEquals("42", restarted.storageSnapshot(ON).get(1));
            restarted.remove(ON);
            assertNull(restarted.ingressPolicy(ON));
            assertFalse(new File(directory, ON + ".state.json").exists());
        } finally {
            LuaScriptStore.get(app).clearAll();
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        }
    }

    @Test public void apkReplacementPreservesEnablementAndPersistedValues()
            throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore initial = LuaScriptStore.get(app);
        initial.clearAll();
        File directory = new File(app.getFilesDir(), "lua_scripts");
        File marker = new File(app.getNoBackupFilesDir(), "lua_approvals_v1");
        byte[] onSource = "tiarca.on('message', function(e) end)"
                .getBytes(StandardCharsets.UTF_8);
        byte[] offSource = "tiarca.on('command', function(e) end)"
                .getBytes(StandardCharsets.UTF_8);
        byte[] multiSource = "tiarca.on('connected', function(e) end)"
                .getBytes(StandardCharsets.UTF_8);
        try {
            assertTrue("Normal upgrade retains consent marker", marker.isFile());
            Files.write(new File(directory, ON + ".lua").toPath(), onSource);
            Files.write(new File(directory, OFF + ".lua").toPath(), offSource);
            Files.write(new File(directory, MULTI + ".lua").toPath(), multiSource);
            Files.write(new File(directory, ON + ".state.json").toPath(),
                    "{\"counter\":\"42\"}".getBytes(StandardCharsets.UTF_8));
            JSONArray array = new JSONArray();
            array.put(script(ON, onSource, true));
            array.put(script(OFF, offSource, false));
            JSONObject multi = script(MULTI, multiSource, true);
            multi.put("servers", new JSONArray().put(NETWORK).put(SECOND_NETWORK));
            array.put(multi);
            Files.write(new File(directory, "index.json").toPath(),
                    array.toString().getBytes(StandardCharsets.UTF_8));

            // Same files, new store singleton: represents a fresh app process
            // after replacing the installed APK without clearing user data.
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            LuaScriptStore afterUpdate = LuaScriptStore.get(app);
            LuaScriptStore.Script active = afterUpdate.find(ON);
            LuaScriptStore.Script inactive = afterUpdate.find(OFF);
            LuaScriptStore.Script multiActive = afterUpdate.find(MULTI);
            assertNotNull(active);
            assertNotNull(inactive);
            assertNotNull(multiActive);
            assertTrue(active.enabled);
            assertEquals(java.util.Collections.singletonList(NETWORK), active.serverIds);
            assertFalse(inactive.enabled);
            assertFalse(inactive.allowStorage);
            assertArrayEquals(onSource, afterUpdate.sourceBytes(active));
            assertEquals(java.util.Arrays.asList(NETWORK, SECOND_NETWORK),
                    multiActive.serverIds);
            assertTrue(multiActive.isEnabledOn(SECOND_NETWORK));
            assertEquals("42", afterUpdate.storageSnapshot(ON).get(1));
            assertTrue(afterUpdate.enabledOn(NETWORK).stream()
                    .anyMatch(s -> ON.equals(s.id)));
            assertTrue(afterUpdate.enabledOn(SECOND_NETWORK).stream()
                    .anyMatch(s -> MULTI.equals(s.id)));
            assertFalse(afterUpdate.enabledOn(SECOND_NETWORK).stream()
                    .anyMatch(s -> OFF.equals(s.id)));
            assertTrue(marker.isFile());
        } finally {
            LuaScriptStore.get(app).clearAll();
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        }
    }

    @Test public void maximumLegalIndexSurvivesWriteRestartAndBackup() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        LuaScriptStore store = LuaScriptStore.get(app);
        store.clearAll();
        File directory = new File(app.getFilesDir(), "lua_scripts");
        File backup = File.createTempFile("lua-max-index-", ".zip", app.getCacheDir());
        JSONArray index = new JSONArray();
        try {
            String longError = new String(new char[240]).replace('\0', '\u0001');
            String longName = new String(new char[76]).replace('\0', '"') + ".lua";
            for (int i = 0; i < LuaScriptStore.MAX_SCRIPTS; i++) {
                String id = java.util.UUID.randomUUID().toString();
                byte[] source = ("return " + i).getBytes(StandardCharsets.UTF_8);
                JSONObject entry = script(id, source, true);
                JSONArray networks = new JSONArray();
                for (int j = 0; j < LuaScriptStore.MAX_NETWORKS_PER_SCRIPT; j++)
                    networks.put(java.util.UUID.randomUUID().toString());
                entry.put("servers", networks);
                entry.put("name", longName);
                entry.put("error", longError);
                index.put(entry);
                Files.write(new File(directory, id + ".lua").toPath(), source);
            }
            byte[] encoded = index.toString().getBytes(StandardCharsets.UTF_8);
            assertTrue("Former 16 KiB reader rejected this legal index", encoded.length > 16384);
            Files.write(new File(directory, "index.json").toPath(), encoded);
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            store = LuaScriptStore.get(app);
            assertEquals(LuaScriptStore.MAX_SCRIPTS, store.list().size());
            store.disable(store.list().get(0).id);
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
            store = LuaScriptStore.get(app);
            assertEquals(LuaScriptStore.MAX_SCRIPTS, store.list().size());
            try (java.io.OutputStream output = new java.io.FileOutputStream(backup);
                 io.mrarm.irc.util.BackupArchive.Writer archive =
                         new io.mrarm.irc.util.BackupArchive.Writer(output, null)) {
                store.exportToBackup(archive);
            }
            try (net.lingala.zip4j.ZipFile zip = new net.lingala.zip4j.ZipFile(backup)) {
                store.restoreFromBackup(zip);
            }
            assertEquals(LuaScriptStore.MAX_SCRIPTS, store.list().size());
            for (LuaScriptStore.Script item : store.list()) {
                assertFalse(item.enabled);
                assertEquals(LuaScriptStore.MAX_NETWORKS_PER_SCRIPT, item.serverIds.size());
            }
        } finally {
            store.clearAll();
            backup.delete();
            ReflectionHelpers.setStaticField(LuaScriptStore.class, "instance", null);
        }
    }
}
