package io.mrarm.irc.dialog;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.*;

/** Source-level guard; keyboard placement still requires Candidate device checks. */
public class OperatorComposerInsetsTest {
    private String source(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/java/io/mrarm/irc/" + path)),
                StandardCharsets.UTF_8);
    }

    @Test public void bothModerationDialogsUseSharedImeHandling() throws Exception {
        for (String path : new String[]{"dialog/OperatorActionsComposerDialog.java",
                "lua/LuaEjectConfirmation.java"}) {
            String dialog = source(path);
            int prepare = dialog.indexOf("DialogImeInsets.prepare(window)");
            int show = dialog.indexOf("dialog.show();", prepare);
            int attach = dialog.indexOf("DialogImeInsets.attach(window, scroll", show);
            assertTrue(path, prepare >= 0 && show > prepare && attach > show);
            assertFalse(path, dialog.contains("SOFT_INPUT_ADJUST_RESIZE"));
        }
    }

    @Test public void sharedHandlingUsesModernInsetsAndLegacyResizeOnlyBeforeApi30() throws Exception {
        String helper = source("view/DialogImeInsets.java");
        assertTrue(helper.contains("if (Build.VERSION.SDK_INT < 30)"));
        assertTrue(helper.contains("prepareLegacy(window)"));
        assertTrue(helper.contains("WindowCompat.setDecorFitsSystemWindows(window, false)"));
        assertTrue(helper.contains("if (Build.VERSION.SDK_INT >= 30)"));
        assertTrue(helper.contains("ViewCompat.setOnApplyWindowInsetsListener(root,"));
        assertTrue(helper.contains("WindowInsetsCompat.Type.ime()"));
        assertTrue(helper.contains("WindowInsetsCompat.Type.systemBars()"));
        assertTrue(helper.contains("WindowInsetsCompat.Type.displayCutout()"));
        assertTrue(helper.contains("scroll.addOnLayoutChangeListener("));
        assertEquals(1, helper.split("SOFT_INPUT_ADJUST_RESIZE", -1).length - 1);
    }
}
