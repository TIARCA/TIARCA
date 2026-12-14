package io.mrarm.irc.lua;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Source-level checks; IPC and process isolation still require on-device tests. */
public class LuaDiagnosticIntegrationTest {
    @Test public void isolatedAndNonExportedService() throws Exception {
        String manifest = new String(Files.readAllBytes(Path.of("src/main/AndroidManifest.xml")),
                StandardCharsets.UTF_8);
        assertTrue(manifest.contains("android:name=\".lua.LuaDiagnosticService\""));
        assertTrue(manifest.contains("android:isolatedProcess=\"true\""));
        assertTrue(manifest.contains("android:process=\":lua_sandbox\""));
        assertTrue(manifest.contains("android:exported=\"false\""));
    }

    @Test public void probeHasNoFilesystemOrIrcAccess() throws Exception {
        String code = new String(Files.readAllBytes(
                Path.of("src/main/java/io/mrarm/irc/lua/LuaDiagnosticService.java")),
                StandardCharsets.UTF_8);
        assertTrue(code.contains("Process.isIsolated()"));
        assertFalse(code.contains("getFilesDir("));
        assertFalse(code.contains("openFileInput("));
        assertFalse(code.contains("sendRaw"));
        assertTrue(code.contains("case \"loop\""));
        assertTrue(code.contains("case \"memory\""));
    }

    @Test public void sendConsentIsVisibleAndExplicitlyOptIn() throws Exception {
        String activity = new String(Files.readAllBytes(
                Path.of("src/main/java/io/mrarm/irc/lua/LuaScriptsActivity.java")),
                StandardCharsets.UTF_8);
        // A message and a list in the same AlertDialog hid the send checkbox.
        // The dialog must contain both the explanatory text and a separate checkbox.
        assertTrue(activity.contains("new CheckBox(this)"));
        assertTrue(activity.contains("allowSend.setText(R.string.lua_scripts_send_permission)"));
        // New scripts begin with no send permission; reconfiguration can
        // preselect permissions already granted on the original network.
        assertTrue(activity.contains(
                "allowSend.setChecked(script.enabled && script.allowSend)"));
        assertTrue(activity.contains("content.addView(allowSend)"));
        assertTrue(activity.contains(".setView(scroll)"));
        assertTrue(activity.contains("allowSend.isChecked()"));
        // Network choices and permissions are two distinct dialogs; neither
        // list selection nor checked permissions can silently enable a script.
        assertTrue(activity.contains(".setMultiChoiceItems(labels, checked,"));
        assertTrue(activity.contains("askPermission(script, selected)"));
        assertTrue(activity.contains("store.enable(script.id, ids,"));
    }

    @Test public void diagnosticTestScreenIsNoLongerInOrdinarySettings()
            throws Exception {
        String settings = new String(Files.readAllBytes(Path.of(
                "src/main/java/io/mrarm/irc/SettingsActivity.java")),
                StandardCharsets.UTF_8);
        String manifest = new String(Files.readAllBytes(Path.of(
                "src/main/AndroidManifest.xml")), StandardCharsets.UTF_8);
        assertFalse(settings.contains("LuaDiagnosticsActivity.class"));
        assertFalse(manifest.contains("android:name=\".lua.LuaDiagnosticsActivity\""));
        assertTrue(manifest.contains("android:name=\".lua.LuaDiagnosticService\""));
    }

    @Test public void localLuaCommandIsNotRawIrcOrRegularMessage() throws Exception {
        String composer = new String(Files.readAllBytes(Path.of(
                "src/main/java/io/mrarm/irc/chat/ChatFragmentSendMessageHelper.java")),
                StandardCharsets.UTF_8);
        String coordinator = new String(Files.readAllBytes(Path.of(
                "src/main/java/io/mrarm/irc/lua/LuaScriptDispatcher.java")),
                StandardCharsets.UTF_8);
        String service = new String(Files.readAllBytes(Path.of(
                "src/main/java/io/mrarm/irc/lua/LuaDiagnosticService.java")),
                StandardCharsets.UTF_8);
        assertTrue(composer.contains("LuaScriptDispatcher.get(mContext).onCommand("));
        assertTrue(composer.contains("text.regionMatches(true, 0, \"/lua\""));
        // Local Lua handling must terminate before service/normal IRC sends.
        // The composer now captures a validated destination once.
        assertTrue(composer.contains("final String selectedChannel = mCurrentChannel;"));
        assertTrue(composer.contains("mFragment.canSendTo(selectedChannel)"));
        assertTrue(composer.contains("mFragment.getConnectionInfo(), selectedChannel, command)"));
        assertTrue(composer.contains("return;\n        }\n        if (selectedChannel == null)"));
        assertTrue(composer.contains("selectedChannel, draft, this);"));
        assertTrue(coordinator.contains("public boolean onCommand("));
        assertTrue(coordinator.contains("return enqueue(\"command\""));
        assertTrue(service.contains("LuaEventSubscriptions.eventIndex(event) < 0"));
    }

    @Test public void luaDocumentImportUsesModernResultContract() throws Exception {
        String activity = new String(Files.readAllBytes(Path.of(
                "src/main/java/io/mrarm/irc/lua/LuaScriptsActivity.java")),
                StandardCharsets.UTF_8);
        assertTrue(activity.contains("new ActivityResultContracts.OpenDocument()"));
        assertTrue(activity.contains("luaPicker.launch(new String[]{\"*/*\"})"));
        assertTrue(activity.contains("store.importFromUri(selected)"));
        assertFalse(activity.contains("startActivityForResult("));
        assertFalse(activity.contains("onActivityResult("));
    }

    @Test public void nativeBuildUsesVendoredSource() throws Exception {
        String cmake = new String(Files.readAllBytes(Path.of("src/main/cpp/CMakeLists.txt")),
                StandardCharsets.UTF_8);
        assertTrue(cmake.contains("third_party/lua-5.5.1"));
        assertFalse(cmake.contains("file(DOWNLOAD"));
        assertFalse(cmake.contains("ExternalProject_Add"));
    }
}
