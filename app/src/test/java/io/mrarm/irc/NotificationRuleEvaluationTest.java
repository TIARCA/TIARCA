package io.mrarm.irc;

import io.mrarm.irc.config.NotificationRule;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class NotificationRuleEvaluationTest {
    private static NotificationRule rule(String name, boolean formatting) {
        NotificationRule rule = new NotificationRule(name, NotificationRule.AppliesToEntry.any(), null);
        rule.settings.mentionFormatting = formatting;
        return rule;
    }

    @Test public void topRuleWinsAndMatchIsReusedForPlaybackAndMention() {
        NotificationRule top = rule("playback", false);
        NotificationRule nick = rule("nick", true);
        AtomicInteger evaluations = new AtomicInteger();
        NotificationManager.RuleEvaluation evaluation = new NotificationManager.RuleEvaluation(
                Collections.singletonList(top),
                () -> { throw new AssertionError("User rules should not be loaded"); },
                Collections.singletonList(nick), nick,
                rule -> { evaluations.incrementAndGet(); return true; });
        assertSame(top, evaluation.notificationRule());
        assertFalse(evaluation.isMention());
        assertTrue(evaluation.matches(top));
        assertEquals(1, evaluations.get());
    }

    @Test public void customNotificationDoesNotHideDisabledNickMention() {
        NotificationRule top = rule("playback", false);
        NotificationRule custom = rule("custom", false);
        NotificationRule nick = rule("nick", true);
        nick.settings.enabled = false;
        Map<NotificationRule, Integer> counts = new IdentityHashMap<>();
        NotificationManager.RuleEvaluation evaluation = new NotificationManager.RuleEvaluation(
                Collections.singletonList(top), () -> Collections.singletonList(custom),
                Collections.singletonList(nick), nick, rule -> {
                    counts.merge(rule, 1, Integer::sum);
                    return rule != top;
                });
        assertSame(custom, evaluation.notificationRule());
        assertTrue(evaluation.isMention());
        assertFalse(evaluation.matches(top));
        assertEquals(Integer.valueOf(1), counts.get(top));
        assertEquals(Integer.valueOf(1), counts.get(custom));
        assertEquals(Integer.valueOf(1), counts.get(nick));
    }

    @Test public void bottomRuleDoesNotInventMentionAndMissesAreCached() {
        NotificationRule top = rule("playback", false);
        NotificationRule nick = rule("nick", true);
        NotificationRule custom = rule("custom", true);
        NotificationRule direct = rule("direct", true);
        Map<NotificationRule, Integer> counts = new IdentityHashMap<>();
        NotificationManager.RuleEvaluation evaluation = new NotificationManager.RuleEvaluation(
                Collections.singletonList(top), () -> Collections.singletonList(custom),
                Arrays.asList(nick, direct), nick, rule -> {
                    counts.merge(rule, 1, Integer::sum);
                    return rule == direct;
                });
        assertSame(direct, evaluation.notificationRule());
        assertFalse(evaluation.isMention());
        assertEquals(4, counts.size());
        for (int count : counts.values()) assertEquals(1, count);
    }
}
