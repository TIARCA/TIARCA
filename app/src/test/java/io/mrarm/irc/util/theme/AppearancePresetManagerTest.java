package io.mrarm.irc.util.theme;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import androidx.core.content.res.ResourcesCompat;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import io.mrarm.irc.R;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.MessageFormatSettings;
import io.mrarm.irc.config.QuickCommandSettings;
import io.mrarm.irc.config.RightClockSettings;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.util.MessageBuilder;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AppearancePresetManagerTest {

    private Context context;
    private SharedPreferences preferences;
    private AppearancePresetManager manager;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        SettingsHelper.getInstance(context);
        preferences = DefaultPreferences.get(context);
        preferences.edit().clear().commit();
        manager = new AppearancePresetManager(context, false);
    }

    @After
    public void tearDown() {
        manager.closeForTests();
    }

    @Test
    public void freshInstallDefaultsToGraphicLight() {
        manager.closeForTests();
        preferences.edit().clear().commit();

        manager = new AppearancePresetManager(context, true);

        assertEquals(AppearancePreset.GRAPHIC_LIGHT, manager.getCurrentPreset());
        assertEquals("default", preferences.getString(AppSettings.PREF_THEME, null));
        assertEquals("default", preferences.getString(ChatSettings.PREF_FONT, null));
        assertEquals(14, preferences.getInt(ChatSettings.PREF_FONT_SIZE, -1));
        assertTrue(preferences.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, false));
        assertTrue(preferences.getBoolean(MessageFormatSettings.PREF_MESSAGE_CUSTOM_AVATARS, false));
        assertTrue(preferences.getBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, false));
    }

    @Test
    public void storedPresetIsNotOverwrittenOnFreshInstallCheck() {
        manager.closeForTests();
        preferences.edit().clear()
                .putString(AppearancePresetManager.PREF_APPEARANCE_PRESET,
                        AppearancePreset.IRC_DARK.getId())
                .putString(AppSettings.PREF_THEME, "default_dark")
                .commit();

        manager = new AppearancePresetManager(context, true);

        assertEquals(AppearancePreset.IRC_DARK, manager.getCurrentPreset());
        assertEquals("default_dark", preferences.getString(AppSettings.PREF_THEME, null));
    }

    @Test
    public void upgradeWithoutPresetKeepsHistoricalDefaultDetection() {
        manager.closeForTests();
        preferences.edit().clear()
                .putString(AppSettings.PREF_THEME, "default_dark")
                .commit();

        manager = new AppearancePresetManager(context, false);

        assertEquals(AppearancePreset.IRC_DARK, manager.getCurrentPreset());
        assertFalse(preferences.contains(MessageFormatSettings.PREF_MESSAGE_AVATARS));
    }

    @Test
    public void ircLightAppliesHistoricalLightAppearance() {
        manager.applyPreset(AppearancePreset.IRC_LIGHT);

        assertEquals("default", preferences.getString(AppSettings.PREF_THEME, null));
        assertEquals("default", preferences.getString(ChatSettings.PREF_FONT, null));
        assertEquals(12, preferences.getInt(ChatSettings.PREF_FONT_SIZE, -1));
        assertFalse(preferences.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, true));
        assertFalse(preferences.getBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, true));
    }

    @Test
    public void ircDarkAppliesHistoricalDarkAppearance() {
        manager.applyPreset(AppearancePreset.IRC_DARK);

        assertEquals("default_dark", preferences.getString(AppSettings.PREF_THEME, null));
        assertEquals(AppearancePreset.IRC_DARK, manager.getCurrentPreset());
    }

    @Test
    public void graphicPresetsEnableAvatarsAndRightClock() {
        manager.applyPreset(AppearancePreset.GRAPHIC_LIGHT);
        assertEquals("default", preferences.getString(AppSettings.PREF_THEME, null));
        assertTrue(preferences.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, false));
        assertTrue(preferences.getBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, false));

        manager.applyPreset(AppearancePreset.GRAPHIC_DARK);
        assertEquals("default_dark", preferences.getString(AppSettings.PREF_THEME, null));
        assertTrue(preferences.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, false));
        assertTrue(preferences.getBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, false));
    }

    @Test
    public void softUsesGraphicLayoutAndAtkinsonWithRightClock() {
        manager.applyPreset(AppearancePreset.SOFT);
        assertEquals("soft_dark", preferences.getString(AppSettings.PREF_THEME, null));
        assertEquals(AppearancePreset.SOFT, manager.getCurrentPreset());
        assertEquals(AppearancePresetManager.FONT_ATKINSON_HYPERLEGIBLE_NEXT,
                preferences.getString(ChatSettings.PREF_FONT, null));
        assertTrue(preferences.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, false));
        assertTrue(preferences.getBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, false));
        assertEquals("HH:mm", MessageBuilder.getInstance(context).getMessageTimeFormat().toPattern());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getMessageFormat());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getMentionMessageFormat());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getActionMessageFormat());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getActionMentionMessageFormat());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getNoticeMessageFormat());
    }

    @Test
    public void terminalUsesCompactSystemMonospaceAndVisiblePrefixes() {
        manager.applyPreset(AppearancePreset.TERMINAL);

        assertEquals("terminal_dark", preferences.getString(AppSettings.PREF_THEME, null));
        assertEquals("monospace", preferences.getString(ChatSettings.PREF_FONT, null));
        assertEquals(10, preferences.getInt(ChatSettings.PREF_FONT_SIZE, -1));
        assertHasPrefixChip(MessageBuilder.getInstance(context).getMessageFormat());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getActionMessageFormat());
        assertHasPrefixChip(MessageBuilder.getInstance(context).getNoticeMessageFormat());
    }

    @Test
    public void colorBlindUsesAtkinsonAt16SpAndRedundantMentionStyle() {
        manager.applyPreset(AppearancePreset.COLOR_BLIND);

        assertEquals("high_contrast_light",
                preferences.getString(AppSettings.PREF_THEME, null));
        assertEquals(AppearancePresetManager.FONT_ATKINSON_HYPERLEGIBLE_NEXT,
                preferences.getString(ChatSettings.PREF_FONT, null));
        assertEquals(16, preferences.getInt(ChatSettings.PREF_FONT_SIZE, -1));
        assertEquals("HH:mm", MessageBuilder.getInstance(context)
                .getMessageTimeFormat().toPattern());
        assertNotNull(ResourcesCompat.getFont(context, R.font.atkinson_hyperlegible_next));
        assertHasPrefixChip(MessageBuilder.getInstance(context).getMessageFormat());
        Spanned mention = (Spanned) MessageBuilder.getInstance(context)
                .getMentionMessageFormat();
        assertTrue(mention.getSpans(0, mention.length(), StyleSpan.class).length > 0);
        assertTrue(mention.getSpans(0, mention.length(), UnderlineSpan.class).length > 0);
    }

    @Test
    public void everyBuiltInPresetUsesBoldSenderNicknames() {
        MessageBuilder builder = MessageBuilder.getInstance(context);
        for (AppearancePreset preset : AppearancePreset.values()) {
            if (!preset.isApplicable())
                continue;
            manager.applyPreset(preset);
            assertSenderBold(builder.getMessageFormat());
            assertSenderBold(builder.getMentionMessageFormat());
            assertSenderBold(builder.getActionMessageFormat());
            assertSenderBold(builder.getActionMentionMessageFormat());
            assertSenderBold(builder.getNoticeMessageFormat());
            assertMessageBodyBold(builder.getMentionMessageFormat(), true);
            assertMessageBodyBold(builder.getActionMentionMessageFormat(), true);
            assertMessageBodyBold(builder.getMessageFormat(), false);
            assertMessageBodyBold(builder.getActionMessageFormat(), false);
        }
    }

    @Test
    public void existingBuiltInPresetGainsBoldMentionsWithoutResettingOtherFormats() {
        manager.applyPreset(AppearancePreset.IRC_LIGHT);
        MessageBuilder builder = MessageBuilder.getInstance(context);
        CharSequence normal = builder.getMessageFormat();
        CharSequence action = builder.getActionMessageFormat();
        CharSequence oldMention = withoutBoldMessageBody(builder.getMentionMessageFormat());
        CharSequence oldActionMention = withoutBoldMessageBody(builder.getActionMentionMessageFormat());

        manager.closeForTests();
        builder.setMentionMessageFormat(oldMention);
        builder.setActionMentionMessageFormat(oldActionMention);
        preferences.edit()
                .putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_MENTION,
                        SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(oldMention)))
                .putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION_MENTION,
                        SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(oldActionMention)))
                .commit();

        manager = new AppearancePresetManager(context, false);
        assertEquals(AppearancePreset.IRC_LIGHT, manager.getCurrentPreset());
        assertMessageBodyBold(builder.getMentionMessageFormat(), true);
        assertMessageBodyBold(builder.getActionMentionMessageFormat(), true);
        assertEquals(normal.toString(), builder.getMessageFormat().toString());
        assertEquals(action.toString(), builder.getActionMessageFormat().toString());
    }

    @Test
    public void existingCustomPresetRetainsUnboldedMentionBody() {
        manager.applyPreset(AppearancePreset.IRC_LIGHT);
        MessageBuilder builder = MessageBuilder.getInstance(context);
        CharSequence oldMention = withoutBoldMessageBody(builder.getMentionMessageFormat());
        CharSequence oldActionMention = withoutBoldMessageBody(builder.getActionMentionMessageFormat());

        manager.closeForTests();
        builder.setMentionMessageFormat(oldMention);
        builder.setActionMentionMessageFormat(oldActionMention);
        preferences.edit()
                .putString(AppearancePresetManager.PREF_APPEARANCE_PRESET,
                        AppearancePreset.CUSTOM.getId())
                .putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_MENTION,
                        SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(oldMention)))
                .putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION_MENTION,
                        SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(oldActionMention)))
                .commit();

        manager = new AppearancePresetManager(context, false);
        assertEquals(AppearancePreset.CUSTOM, manager.getCurrentPreset());
        assertMessageBodyBold(builder.getMentionMessageFormat(), false);
        assertMessageBodyBold(builder.getActionMentionMessageFormat(), false);
    }

    @Test
    public void colorBlindEventsAreNotItalic() {
        manager.applyPreset(AppearancePreset.COLOR_BLIND);

        Spanned event = (Spanned) MessageBuilder.getInstance(context).getEventMessageFormat();
        for (StyleSpan span : event.getSpans(0, event.length(), StyleSpan.class))
            assertFalse(span.getStyle() == Typeface.ITALIC);
    }

    @Test
    public void presetObserversSeeTheCompleteSelectionInEveryCallback() {
        manager.applyPreset(AppearancePreset.IRC_LIGHT);
        java.util.concurrent.atomic.AtomicInteger observed = new java.util.concurrent.atomic.AtomicInteger();
        SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
            if (!AppearancePresetManager.isAppearancePreference(key)) return;
            assertEquals(AppearancePreset.TERMINAL.getId(),
                    prefs.getString(AppearancePresetManager.PREF_APPEARANCE_PRESET, null));
            assertEquals("terminal_dark", prefs.getString(AppSettings.PREF_THEME, null));
            assertEquals("monospace", prefs.getString(ChatSettings.PREF_FONT, null));
            assertEquals(10, prefs.getInt(ChatSettings.PREF_FONT_SIZE, -1));
            assertEquals("[HH:mm:ss]", prefs.getString(MessageFormatSettings.PREF_MESSAGE_TIME_FORMAT, null));
            assertFalse(prefs.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, true));
            observed.incrementAndGet();
        };
        preferences.registerOnSharedPreferenceChangeListener(listener);
        try {
            manager.applyPreset(AppearancePreset.TERMINAL);
            assertTrue(observed.get() > 0);
        } finally {
            preferences.unregisterOnSharedPreferenceChangeListener(listener);
        }
    }

    @Test
    public void manualVisualChangeMarksPresetCustom() {
        manager.applyPreset(AppearancePreset.IRC_LIGHT);
        preferences.edit().putInt(ChatSettings.PREF_FONT_SIZE, 17).commit();

        assertEquals(AppearancePreset.CUSTOM, manager.getCurrentPreset());
    }

    @Test
    public void nonVisualChangeLeavesPresetSelected() {
        manager.applyPreset(AppearancePreset.IRC_DARK);
        preferences.edit().putBoolean(QuickCommandSettings.PREF_ENABLED, false).commit();

        assertEquals(AppearancePreset.IRC_DARK, manager.getCurrentPreset());
    }

    @Test
    public void portableInterfaceOptionsDoNotDirtyGraphicPreset() {
        manager.applyPreset(AppearancePreset.IRC_DARK);

        preferences.edit()
                .putBoolean(ChatSettings.PREF_GLOBAL_FONT_ENABLED, true)
                .putBoolean(ChatSettings.PREF_TEXT_AUTOCORRECT_ENABLED, false)
                .putBoolean(ChatSettings.PREF_SEND_BOX_ALWAYS_MULTILINE, true)
                .commit();

        assertEquals(AppearancePreset.IRC_DARK, manager.getCurrentPreset());
    }

    @Test
    public void applyingPresetDoesNotDirtyItself() {
        manager.applyPreset(AppearancePreset.TERMINAL);

        assertFalse(manager.isApplyingPreset());
        assertEquals(AppearancePreset.TERMINAL, manager.getCurrentPreset());
    }

    @Test
    public void legacyFixedWidthPreferenceIsRemovedAndCannotPersist() {
        manager.closeForTests();
        preferences.edit()
                .putBoolean(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH, false)
                .commit();

        manager = new AppearancePresetManager(context, false);
        assertFalse(preferences.contains(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH));

        preferences.edit()
                .putBoolean(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH, false)
                .commit();
        assertFalse(preferences.contains(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH));

        manager.applyPreset(AppearancePreset.IRC_DARK);
        assertFalse(preferences.contains(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH));
    }

    private static void assertMessageBodyBold(CharSequence format, boolean expected) {
        Spanned text = (Spanned) format;
        for (MessageBuilder.MetaChipSpan chip : text.getSpans(0, text.length(),
                MessageBuilder.MetaChipSpan.class)) {
            if (chip.getType() != MessageBuilder.MetaChipSpan.TYPE_MESSAGE)
                continue;
            int start = text.getSpanStart(chip);
            int end = text.getSpanEnd(chip);
            boolean bold = false;
            for (StyleSpan span : text.getSpans(start, end, StyleSpan.class)) {
                if ((span.getStyle() & Typeface.BOLD) != 0
                        && text.getSpanStart(span) <= start && text.getSpanEnd(span) >= end)
                    bold = true;
            }
            assertEquals(expected, bold);
            return;
        }
        throw new AssertionError("Message body chip missing");
    }

    private static CharSequence withoutBoldMessageBody(CharSequence source) {
        SpannableString result = new SpannableString(source);
        for (MessageBuilder.MetaChipSpan chip : result.getSpans(0, result.length(),
                MessageBuilder.MetaChipSpan.class)) {
            if (chip.getType() != MessageBuilder.MetaChipSpan.TYPE_MESSAGE)
                continue;
            int start = result.getSpanStart(chip);
            int end = result.getSpanEnd(chip);
            for (StyleSpan span : result.getSpans(start, end, StyleSpan.class)) {
                if ((span.getStyle() & Typeface.BOLD) != 0
                        && result.getSpanStart(span) <= start && result.getSpanEnd(span) >= end)
                    result.removeSpan(span);
            }
        }
        return result;
    }

    private static void assertHasPrefixChip(CharSequence format) {
        Spanned spanned = (Spanned) format;
        for (MessageBuilder.MetaChipSpan chip : spanned.getSpans(0, spanned.length(),
                MessageBuilder.MetaChipSpan.class)) {
            if (chip.getType() == MessageBuilder.MetaChipSpan.TYPE_SENDER_PREFIX)
                return;
        }
        throw new AssertionError("Sender-prefix chip missing");
    }

    private static void assertSenderBold(CharSequence format) {
        Spanned spanned = (Spanned) format;
        for (MessageBuilder.MetaChipSpan chip : spanned.getSpans(0, spanned.length(),
                MessageBuilder.MetaChipSpan.class)) {
            if (chip.getType() != MessageBuilder.MetaChipSpan.TYPE_SENDER)
                continue;
            int start = spanned.getSpanStart(chip);
            int end = spanned.getSpanEnd(chip);
            for (StyleSpan span : spanned.getSpans(start, end, StyleSpan.class)) {
                if (span.getStyle() == Typeface.BOLD || span.getStyle() == Typeface.BOLD_ITALIC)
                    return;
            }
            throw new AssertionError("Sender nickname is not bold");
        }
        throw new AssertionError("Sender chip missing");
    }
}
