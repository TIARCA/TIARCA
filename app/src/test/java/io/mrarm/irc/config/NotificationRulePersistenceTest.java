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
}
