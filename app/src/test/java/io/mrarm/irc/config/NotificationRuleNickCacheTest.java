package io.mrarm.irc.config;

import org.junit.Test;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import io.mrarm.irc.NotificationManager;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class NotificationRuleNickCacheTest {

    private static NotificationRule nickRule() {
        return new NotificationRule("nick", NotificationRule.AppliesToEntry.channelEvents(),
                "(^|[ ,:;@])${nick}($|[ ,:;'?])", true);
    }

    @Test
    public void recognizesAutocompletedTabAndRebuildsAfterNickChange() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);

        Pattern initial = rule.getCompiledPattern(conn, "Marco");
        assertTrue(initial.matcher("Marco: puoi leggere?").find());
        assertFalse(initial.matcher("MarcoAway: puoi leggere?").find());
        assertSame(initial, rule.getCompiledPattern(conn, "Marco"));

        Pattern renamed = rule.getCompiledPattern(conn, "MarcoAway");
        assertTrue(renamed.matcher("MarcoAway: puoi leggere?").find());
        assertFalse(renamed.matcher("Marco: puoi leggere?").find());
        assertSame(renamed, rule.getCompiledPattern(conn, "MarcoAway"));
    }

    @Test
    public void sameRuleUsesTheCurrentNickForEachConnection() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager serverA = new NotificationManager.ConnectionManager(null);
        NotificationManager.ConnectionManager serverB = new NotificationManager.ConnectionManager(null);

        Pattern alice = rule.getCompiledPattern(serverA, "Alice");
        Pattern bob = rule.getCompiledPattern(serverB, "Bob");
        assertTrue(alice.matcher("Alice, ci sei?").find());
        assertTrue(bob.matcher("Bob: ciao").find());
        assertFalse(bob.matcher("Alice: ciao").find());
        assertSame(alice, rule.getCompiledPattern(serverA, "Alice"));
    }

    @Test
    public void editingDynamicRuleAlsoRefreshesCachedPattern() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);
        assertTrue(rule.getCompiledPattern(conn, "Marco").matcher("Marco: prova").find());

        rule.setRegex("(^|[ ])${nick}($|[.!])", true);
        assertTrue(rule.getCompiledPattern(conn, "Marco").matcher("ciao Marco!").find());
        assertFalse(rule.getCompiledPattern(conn, "Marco").matcher("Marco: prova").find());

        rule.setRegex("test", false);
        assertTrue(rule.getCompiledPattern(conn, "Marco").matcher("test").find());
        rule.setRegex("altro", false);
        assertFalse(rule.getCompiledPattern(conn, "Marco").matcher("test").find());
        assertTrue(rule.getCompiledPattern(conn, "Marco").matcher("altro").find());
    }

    @Test
    public void quotedNicknameWithRegexCharactersMatchesLiterally() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);
        Pattern pattern = rule.getCompiledPattern(conn, "Marco[IT]");
        assertTrue(pattern.matcher("Marco[IT]: prova").find());
        assertFalse(pattern.matcher("MarcoI: prova").find());
    }

    @Test
    public void staticOrRemovedRegexReleasesDynamicCacheEntry() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);
        rule.getCompiledPattern(conn, "Marco");
        assertTrue(conn.getCompiledPatterns().containsKey(rule));
        rule.setRegex("literal", false);
        assertTrue(rule.getCompiledPattern(conn, "Marco").matcher("literal").find());
        assertFalse(conn.getCompiledPatterns().containsKey(rule));
        rule.setRegex("${nick}", false);
        rule.getCompiledPattern(conn, "Marco");
        rule.setRegex(null, false);
        org.junit.Assert.assertNull(rule.getCompiledPattern(conn, "Marco"));
        assertFalse(conn.getCompiledPatterns().containsKey(rule));
    }

    @Test
    public void deserializedStaticRegexCompilesOnceWithoutConnectionCache() {
        NotificationRule rule = SettingsHelper.getGson().fromJson(
                "{\"regex\":\"literal\",\"regexCaseInsensitive\":true}", NotificationRule.class);
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);
        Pattern pattern = rule.getCompiledPattern(conn, "Marco");
        assertTrue(pattern.matcher("LITERAL").find());
        assertSame(pattern, rule.getCompiledPattern(conn, "Other"));
        assertTrue(conn.getCompiledPatterns().isEmpty());
    }
    @Test
    public void invalidEditPreservesPreviouslyCompiledRule() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);
        Pattern original = rule.getCompiledPattern(conn, "Marco");
        String expression = rule.getRegex();
        try {
            rule.setRegex("[", false);
            fail("Invalid regex accepted");
        } catch (PatternSyntaxException expected) {}
        assertEquals(expression, rule.getRegex());
        assertTrue(rule.isRegexCaseInsensitive());
        assertSame(original, rule.getCompiledPattern(conn, "Marco"));
        try {
            rule.setRegex("${nick}[", false);
            fail("Invalid dynamic regex accepted");
        } catch (PatternSyntaxException expected) {}
        assertSame(original, rule.getCompiledPattern(conn, "Marco"));
    }

    @Test
    public void editingScopeCopyCannotMutateOriginalLists() {
        NotificationRule.AppliesToEntry original = NotificationRule.AppliesToEntry.any();
        original.channels = new ArrayList<>(Arrays.asList("#one"));
        original.nicks = new ArrayList<>(Arrays.asList("nick"));
        original.messageBatches = new ArrayList<>(Arrays.asList("batch"));
        NotificationRule.AppliesToEntry copy = original.clone();
        copy.channels.clear();
        copy.nicks.add("other");
        copy.messageBatches.clear();
        assertEquals(Arrays.asList("#one"), original.channels);
        assertEquals(Arrays.asList("nick"), original.nicks);
        assertEquals(Arrays.asList("batch"), original.messageBatches);
    }

    @Test
    public void literalEditorRoundTripsCurrentWordBoundariesAndQuotedText() {
        NotificationRule rule = new NotificationRule();
        for (String value : Arrays.asList("", "ciao", "a[bc]", "embedded\\E end")) {
            for (boolean wholeWord : new boolean[]{false, true}) {
                rule.setMatchText(value, wholeWord, true);
                String regex = rule.getRegex();
                assertEquals(value, NotificationRule.decodeLiteralRegex(regex, wholeWord));
                org.junit.Assert.assertNull(NotificationRule.decodeLiteralRegex(regex, !wholeWord));
                rule.setMatchText(NotificationRule.decodeLiteralRegex(regex, wholeWord), wholeWord, true);
                assertEquals(regex, rule.getRegex());
            }
        }
        org.junit.Assert.assertNull(NotificationRule.decodeLiteralRegex("(^| |,)\\Qciao\\E($| |,)", true));
        org.junit.Assert.assertNull(NotificationRule.decodeLiteralRegex("\\Qciao\\E.*\\Qmondo\\E", false));
        org.junit.Assert.assertNull(NotificationRule.decodeLiteralRegex(null, false));
    }

    @Test
    public void editorValidationUsesTheProductionRegexCompiler() {
        assertTrue(NotificationRule.isValidRegex(null, false));
        assertTrue(NotificationRule.isValidRegex("${nick}", true));
        assertFalse(NotificationRule.isValidRegex("${nick}[", false));
        assertFalse(NotificationRule.isValidRegex("[", true));
    }

    @Test
    public void dynamicCacheInvalidatesWhenOnlyCaseSensitivityChanges() {
        NotificationRule rule = nickRule();
        NotificationManager.ConnectionManager conn = new NotificationManager.ConnectionManager(null);
        Pattern insensitive = rule.getCompiledPattern(conn, "Marco");
        assertTrue(insensitive.matcher("MARCO: prova").find());
        rule.setRegex(rule.getRegex(), false);
        Pattern sensitive = rule.getCompiledPattern(conn, "Marco");
        assertFalse(sensitive.matcher("MARCO: prova").find());
        assertTrue(sensitive.matcher("Marco: prova").find());
        assertSame(sensitive, rule.getCompiledPattern(conn, "Marco"));
    }
}
