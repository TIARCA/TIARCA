package io.mrarm.irc.util;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowActivityManager;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class DiagnosticLogTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("tiarca_diagnostics", Context.MODE_PRIVATE)
                .edit().clear().commit();
        deleteRecursively(new File(context.getFilesDir(), "diagnostics"));
        deleteRecursively(new File(context.getCacheDir(), "diagnostics"));
        DiagnosticLog.resetForTests();
    }

    @After
    public void tearDown() {
        DiagnosticLog.setEnabled(context, false);
        context.getSharedPreferences("tiarca_diagnostics", Context.MODE_PRIVATE)
                .edit().clear().commit();
        DiagnosticLog.resetForTests();
    }

    @Test
    public void disabledLoggerDoesNotEvaluateMessageSupplier() {
        AtomicBoolean evaluated = new AtomicBoolean(false);

        DiagnosticLog.i(context, "TEST", () -> {
            evaluated.set(true);
            return "expensive diagnostic";
        });

        assertFalse(evaluated.get());
    }

    @Test
    public void sanitizerRedactsCommonCredentialsAndIdentifiers() {
        String input = "PASS hunter2 token=abcdef user@example.com 192.168.1.23 " +
                "https://marco:secret@example.org/path PRIVMSG NickServ :IDENTIFY password123";
        String sanitized = DiagnosticLog.sanitizeForTests(input);

        assertFalse(sanitized.contains("hunter2"));
        assertFalse(sanitized.contains("abcdef"));
        assertFalse(sanitized.contains("user@example.com"));
        assertFalse(sanitized.contains("192.168.1.23"));
        assertFalse(sanitized.contains("marco:secret"));
        assertFalse(sanitized.contains("password123"));
        assertTrue(sanitized.contains("[redacted]"));
        assertTrue(sanitized.contains("[email]"));
        assertTrue(sanitized.contains("[ip]"));
    }

    @Test
    public void enabledLoggerWritesOnlySanitizedShareContent() throws Exception {
        DiagnosticLog.setEnabled(context, true);
        DiagnosticLog.i(context, "AUTH", () ->
                "password=mySecret token=abc123 contact=user@example.com host=10.0.0.8");

        File shared = DiagnosticLog.createShareFile(context);
        String content = new String(Files.readAllBytes(shared.toPath()), StandardCharsets.UTF_8);

        assertTrue(shared.getName().matches("tiarca-log-\\d{4}-\\d{2}-\\d{2}-\\d{2}\\.\\d{2}\\.\\d{2}\\.log"));
        assertTrue(content.contains("Commit: " + io.mrarm.irc.BuildConfig.SOURCE_COMMIT));
        assertTrue(content.contains("TIARCA diagnostic log"));
        assertTrue(content.contains("Android:"));
        assertTrue(content.contains("Device:"));
        assertTrue(content.contains("Locale:"));
        assertTrue(content.contains("Timezone:"));
        assertTrue(content.contains("AUTH"));
        assertTrue(content.contains("["));
        assertFalse(content.contains("mySecret"));
        assertFalse(content.contains("abc123"));
        assertFalse(content.contains("user@example.com"));
        assertFalse(content.contains("10.0.0.8"));
    }

    @Test
    public void contextFreeLoggerWorksAfterInitialization() throws Exception {
        DiagnosticLog.setEnabled(context, true);

        DiagnosticLog.i("DCC", () -> "context-free diagnostic");

        File shared = DiagnosticLog.createShareFile(context);
        String content = new String(Files.readAllBytes(shared.toPath()), StandardCharsets.UTF_8);
        assertTrue(content.contains("I/DCC"));
        assertTrue(content.contains("context-free diagnostic"));
    }

    @Test
    public void contextFreeLoggerDoesNothingBeforeInitialization() {
        AtomicBoolean evaluated = new AtomicBoolean(false);

        DiagnosticLog.i("TEST", () -> {
            evaluated.set(true);
            return "should not run";
        });

        assertFalse(evaluated.get());
    }

    @Test
    public void pseudonymsAreStableWithoutExposingSourceValue() {
        String one = DiagnosticLog.pseudonym("server", "11111111-2222-3333-4444-555555555555");
        String same = DiagnosticLog.pseudonym("server", "11111111-2222-3333-4444-555555555555");
        String other = DiagnosticLog.pseudonym("server", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

        assertEquals(one, same);
        assertNotEquals(one, other);
        assertTrue(one.startsWith("server-"));
        assertFalse(one.contains("11111111"));
    }

    @Test
    public void processExitHistoryIsOptInAndDeduplicatedAcrossRestarts() throws Exception {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ShadowActivityManager shadow = Shadows.shadowOf(manager);
        shadow.addApplicationExitInfo(ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.getPackageName()).setPid(123)
                .setTimestamp(1700000000000L).setReason(ApplicationExitInfo.REASON_SIGNALED)
                .setStatus(9).setImportance(125).setPss(72000).setRss(137000)
                .setDescription("private vendor description").build());
        shadow.addApplicationExitInfo(ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.getPackageName() + ":lua_sandbox:service").setPid(456)
                .setTimestamp(1700000001000L).setReason(ApplicationExitInfo.REASON_OTHER)
                .setDescription("isolated not needed").build());

        String disabled = new String(Files.readAllBytes(DiagnosticLog.createShareFile(context).toPath()),
                StandardCharsets.UTF_8);
        assertFalse(disabled.contains("PROCESS_EXIT"));
        DiagnosticLog.setEnabled(context, true);
        DiagnosticLog.resetForTests();
        DiagnosticLog.initialize(context);
        String enabled = new String(Files.readAllBytes(DiagnosticLog.createShareFile(context).toPath()),
                StandardCharsets.UTF_8);
        assertTrue(enabled.contains("process=main"));
        assertTrue(enabled.contains("process=lua_sandbox"));
        assertTrue(enabled.contains("reason=SIGNALED(2), status=9, importance=125"));
        assertTrue(enabled.contains("pssKiB=72000"));
        assertTrue(enabled.contains("description=isolated_not_needed"));
        assertFalse(enabled.contains("private vendor description"));
        assertEquals(2, enabled.split("I/PROCESS_EXIT", -1).length - 1);

        DiagnosticLog.setEnabled(context, false);
        shadow.addApplicationExitInfo(ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.getPackageName()).setPid(789)
                .setTimestamp(1700000002000L).setReason(ApplicationExitInfo.REASON_ANR).build());
        String afterDisable = new String(Files.readAllBytes(DiagnosticLog.createShareFile(context).toPath()),
                StandardCharsets.UTF_8);
        assertFalse(afterDisable.contains("pid=789"));
    }

    @Test
    @Config(sdk = 28)
    public void oldAndroidCanStillExportDiagnostics() throws Exception {
        DiagnosticLog.setEnabled(context, true);
        String content = new String(Files.readAllBytes(DiagnosticLog.createShareFile(context).toPath()),
                StandardCharsets.UTF_8);
        assertTrue(content.contains("Diagnostic logging enabled"));
        assertFalse(content.contains("PROCESS_EXIT"));
    }

    private static void deleteRecursively(File file) {
        if (!file.exists())
            return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children)
                    deleteRecursively(child);
            }
        }
        file.delete();
    }
}
