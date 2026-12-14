package io.mrarm.irc.config;

import android.content.Context;
import android.util.AtomicFile;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.FileOutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NotificationRulePersistenceTest {
    @Test public void malformedReplacementCannotPartiallyChangeRulesAndAtomicFileRecovers() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        StringWriter original = new StringWriter();
        NotificationRuleManager.saveUserRuleSettings(context, original);
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), NotificationRuleManager.RULES_PATH));
        try {
            NotificationRuleManager.getUserRules(context).clear();
            NotificationRuleManager.getUserRules(context).add(new NotificationRule(
                    "prova è", NotificationRule.AppliesToEntry.any(), "hello"));
            assertTrue(NotificationRuleManager.saveUserRuleSettings(context));
            byte[] committed = file.readFully();
            String valid = new String(committed, StandardCharsets.UTF_8);
            assertTrue(valid.contains("prova è"));
            try {
                NotificationRuleManager.loadUserRuleSettings(new StringReader(
                        valid.replace("\"regex\":\"hello\"", "\"regex\":\"[\"")));
                fail("Invalid regex accepted");
            } catch (IllegalArgumentException expected) { }
            assertEquals("hello", NotificationRuleManager.getUserRules(context).get(0).getRegex());
            try {
                NotificationRuleManager.loadUserRuleSettings(new StringReader("{\"version\":1}"));
                fail("Incomplete settings accepted");
            } catch (IllegalArgumentException expected) { }
            assertEquals("prova è", NotificationRuleManager.getUserRules(context).get(0).getName());
            FileOutputStream pending = file.startWrite();
            pending.write("partial".getBytes(StandardCharsets.UTF_8));
            file.failWrite(pending);
            assertArrayEquals(committed, file.readFully());
            NotificationRuleManager.loadUserRuleSettings(new StringReader(valid));
            assertEquals("prova è", NotificationRuleManager.getUserRules(context).get(0).getName());
        } finally {
            NotificationRuleManager.loadUserRuleSettings(new StringReader(original.toString()));
            file.delete();
        }
    }

    @Test public void failedDraftAndListWriteLeaveActiveRulesAndDiskUnchanged() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        StringWriter original = new StringWriter();
        NotificationRuleManager.saveUserRuleSettings(context, original);
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), NotificationRuleManager.RULES_PATH));
        File blocked = File.createTempFile("notification-blocked", ".tmp", context.getCacheDir());
        Context failure = new android.content.ContextWrapper(context) {
            @Override public File getFilesDir() { return blocked; }
        };
        try {
            NotificationRuleManager.getUserRules(context).clear();
            NotificationRule initial = new NotificationRule("old", NotificationRule.AppliesToEntry.any(), "hello");
            initial.settings.notificationChannelId = "old-channel";
            NotificationRuleManager.getUserRules(context).add(initial);
            assertTrue(NotificationRuleManager.saveUserRuleSettings(context));
            byte[] committed = file.readFully();
            NotificationRule draft = NotificationRuleManager.copyRule(initial);
            draft.setName("new");
            draft.settings.notificationChannelId = null;
            assertFalse(NotificationRuleManager.saveEditedRule(failure, initial, draft));
            assertSame(initial, NotificationRuleManager.getUserRules(context).get(0));
            assertEquals("old-channel", initial.settings.notificationChannelId);
            assertFalse(NotificationRuleManager.saveUserRuleList(failure,
                    java.util.Collections.singletonList(initial), java.util.Collections.emptyList()));
            assertSame(initial, NotificationRuleManager.getUserRules(context).get(0));
            assertArrayEquals(committed, file.readFully());
            assertTrue(NotificationRuleManager.saveEditedRule(context, initial, draft));
            assertSame(draft, NotificationRuleManager.getUserRules(context).get(0));
            assertFalse(NotificationRuleManager.saveEditedRule(context, initial, draft));
            NotificationRuleManager.loadUserRuleSettings(new StringReader(
                    new String(file.readFully(), StandardCharsets.UTF_8)));
            assertEquals("new", NotificationRuleManager.getUserRules(context).get(0).getName());
            assertNull(NotificationRuleManager.getUserRules(context).get(0).settings.notificationChannelId);
        } finally {
            NotificationRuleManager.loadUserRuleSettings(new StringReader(original.toString()));
            file.delete();
            blocked.delete();
        }
    }

    @Test public void failedDefaultEditKeepsLiveSettingsAndStaleListIsRejected() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        StringWriter original = new StringWriter();
        NotificationRuleManager.saveUserRuleSettings(context, original);
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), NotificationRuleManager.RULES_PATH));
        File blocked = File.createTempFile("notification-blocked", ".tmp", context.getCacheDir());
        Context failure = new android.content.ContextWrapper(context) {
            @Override public File getFilesDir() { return blocked; }
        };
        try {
            NotificationRule rule = NotificationRuleManager.sNickMentionRule;
            boolean enabled = rule.settings.enabled;
            NotificationRule draft = NotificationRuleManager.copyRule(rule);
            draft.settings.enabled = !enabled;
            assertFalse(NotificationRuleManager.saveEditedRule(failure, rule, draft));
            assertEquals(enabled, rule.settings.enabled);
            assertTrue(NotificationRuleManager.saveEditedRule(context, rule, draft));
            assertEquals(!enabled, rule.settings.enabled);
            java.util.List<NotificationRule> old = new java.util.ArrayList<>(NotificationRuleManager.getUserRules(context));
            NotificationRule added = new NotificationRule("added", NotificationRule.AppliesToEntry.any(), "test");
            assertTrue(NotificationRuleManager.saveEditedRule(context, null, added));
            assertFalse(NotificationRuleManager.saveUserRuleList(context, old, old));
            assertTrue(NotificationRuleManager.getUserRules(context).contains(added));
        } finally {
            NotificationRuleManager.loadUserRuleSettings(new StringReader(original.toString()));
            file.delete();
            blocked.delete();
        }
    }
}
