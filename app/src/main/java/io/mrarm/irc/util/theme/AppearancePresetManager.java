package io.mrarm.irc.util.theme;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import io.mrarm.irc.MessageFormatSettingsActivity;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.config.AutomatedSenderSettings;
import io.mrarm.irc.config.ChatBackgroundSettings;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.EventDisplaySettings;
import io.mrarm.irc.config.MessageFormatSettings;
import io.mrarm.irc.config.RightClockSettings;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.util.MessageBuilder;

/** Applies complete visual presets to the existing appearance preferences. */
public final class AppearancePresetManager {

    public static final String PREF_APPEARANCE_PRESET = "appearance_preset";
    public static final String FONT_ATKINSON_HYPERLEGIBLE_NEXT =
            "atkinson_hyperlegible_next";

    private static AppearancePresetManager instance;

    public static synchronized AppearancePresetManager getInstance(Context context) {
        Context app=context.getApplicationContext();
        if (instance == null || instance.context != app ||
                instance.preferences != DefaultPreferences.get(app)) {
            if(instance!=null)instance.closeForTests();
            publishedVisuals=null;
            instance = new AppearancePresetManager(app);
        }
        return instance;
    }

    private final Context context;
    private final SharedPreferences preferences;
    private static final java.util.concurrent.atomic.AtomicInteger publications =
            new java.util.concurrent.atomic.AtomicInteger();

    static void beginPublication() {
        publications.incrementAndGet();
    }

    private static volatile java.util.Map<String,Object> publishedVisuals;

    static void endPublication(SharedPreferences prefs) {
        java.util.Map<String,Object> values = new java.util.HashMap<>();
        prefs.getAll().forEach((key,value) -> {
            if (isAppearancePreference(key)) values.put(key,value);
        });
        publishedVisuals = values;
        publications.decrementAndGet();
    }

    static boolean publishedChange(SharedPreferences prefs,String key) {
        if (publishing()) return true;
        java.util.Map<String,Object> values = publishedVisuals;
        return values != null && java.util.Objects.equals(values.get(PREF_APPEARANCE_PRESET),
                prefs.getString(PREF_APPEARANCE_PRESET,null))
                && java.util.Objects.equals(values.get(key),prefs.getAll().get(key));
    }

    static boolean publishing() {
        return publications.get() != 0;
    }

    static void publish(SharedPreferences prefs,SharedPreferences.Editor editor) {
        beginPublication();
        try { editor.apply(); }
        finally { endPublication(prefs); }
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener =
            (preferences, key) -> {
                if (MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH.equals(key)) {
                    if (preferences.contains(key))
                        preferences.edit().remove(key).apply();
                    return;
                }
                if (!isPresetVisualPreference(key) || publishedChange(preferences,key))
                    return;
                if (!AppearancePreset.CUSTOM.getId().equals(preferences.getString(
                        PREF_APPEARANCE_PRESET, AppearancePreset.CUSTOM.getId())))
                    preferences.edit().putString(PREF_APPEARANCE_PRESET,
                            AppearancePreset.CUSTOM.getId()).apply();
            };

    AppearancePresetManager(Context context) {
        this(context, isFreshInstall(context));
    }

    AppearancePresetManager(Context context, boolean freshInstall) {
        this.context = context.getApplicationContext();
        preferences = DefaultPreferences.get(this.context);
        migrateLegacyFixedWidthPreference();
        initializeStoredPreset(freshInstall);
        upgradeBuiltInMentionFormats();
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener);
    }

    private static boolean isFreshInstall(Context context) {
        try {
            PackageInfo packageInfo = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return packageInfo.firstInstallTime == packageInfo.lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void migrateLegacyFixedWidthPreference() {
        if (preferences.contains(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH))
            preferences.edit().remove(MessageFormatSettings.LEGACY_MESSAGE_TIME_FIXED_WIDTH).apply();
    }

    private void initializeStoredPreset(boolean freshInstall) {
        if (preferences.contains(PREF_APPEARANCE_PRESET))
            return;
        if (freshInstall) {
            applyPreset(AppearancePreset.GRAPHIC_LIGHT);
            return;
        }
        AppearancePreset initial = detectUnmodifiedHistoricalDefault();
        preferences.edit().putString(PREF_APPEARANCE_PRESET, initial.getId()).apply();
    }

    private AppearancePreset detectUnmodifiedHistoricalDefault() {
        for (String key : preferences.getAll().keySet()) {
            if (!AppSettings.PREF_THEME.equals(key) && isPresetVisualPreference(key))
                return AppearancePreset.CUSTOM;
        }
        String theme = preferences.getString(AppSettings.PREF_THEME, "default_dark");
        if ("default".equals(theme))
            return AppearancePreset.IRC_LIGHT;
        if ("default_dark".equals(theme))
            return AppearancePreset.IRC_DARK;
        return AppearancePreset.CUSTOM;
    }

    // Existing built-in presets store a snapshot of their formats. Upgrade only the
    // mention body in those snapshots; never rewrite a Custom user's formatting.
    private void upgradeBuiltInMentionFormats() {
        if (!getCurrentPreset().isApplicable())
            return;
        MessageBuilder builder = MessageBuilder.getInstance(context);
        CharSequence originalMention = builder.getMentionMessageFormat();
        CharSequence originalActionMention = builder.getActionMentionMessageFormat();
        CharSequence mention = ensureMentionBodyBold(originalMention);
        CharSequence actionMention = ensureMentionBodyBold(originalActionMention);
        if (mention == originalMention && actionMention == originalActionMention)
            return;

        SharedPreferences.Editor editor = preferences.edit();
        if (mention != originalMention) {
            builder.setMentionMessageFormat(mention);
            editor.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_MENTION,
                    SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(mention)));
        }
        if (actionMention != originalActionMention) {
            builder.setActionMentionMessageFormat(actionMention);
            editor.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION_MENTION,
                    SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(actionMention)));
        }
        publish(preferences,editor);
    }

    private static CharSequence ensureMentionBodyBold(CharSequence format) {
        if (!(format instanceof Spanned))
            return format;
        Spanned spanned = (Spanned) format;
        for (MessageBuilder.MetaChipSpan chip : spanned.getSpans(0, spanned.length(),
                MessageBuilder.MetaChipSpan.class)) {
            if (chip.getType() != MessageBuilder.MetaChipSpan.TYPE_MESSAGE)
                continue;
            int start = spanned.getSpanStart(chip);
            int end = spanned.getSpanEnd(chip);
            for (StyleSpan span : spanned.getSpans(start, end, StyleSpan.class)) {
                if ((span.getStyle() & Typeface.BOLD) != 0
                        && spanned.getSpanStart(span) <= start
                        && spanned.getSpanEnd(span) >= end)
                    return format;
            }
            SpannableString updated = new SpannableString(format);
            updated.setSpan(new StyleSpan(Typeface.BOLD), start, end,
                    MessageBuilder.FORMAT_SPAN_FLAGS);
            return updated;
        }
        return format;
    }

    public AppearancePreset getCurrentPreset() {
        return AppearancePreset.fromId(preferences.getString(
                PREF_APPEARANCE_PRESET, AppearancePreset.CUSTOM.getId()));
    }

    public boolean isApplyingPreset() {
        return publishing();
    }

    public void applyPreset(AppearancePreset preset) {
        if (preset == null || !preset.isApplicable())
            return;
        SharedPreferences.Editor editor = preferences.edit();
        applyTheme(preset, editor);
        applySimplePreferences(preset, editor);
        applyMessageFormats(preset, editor);
        publish(preferences,editor.putString(PREF_APPEARANCE_PRESET, preset.getId()));
        ChatBackgroundSettings.clearImages(context);
    }

    private void applyTheme(AppearancePreset preset, SharedPreferences.Editor editor) {
        String themeId;
        switch (preset) {
            case IRC_LIGHT:
            case GRAPHIC_LIGHT:
                themeId = "default";
                break;
            case SOFT:
                themeId = "soft_dark";
                break;
            case TERMINAL:
                themeId = "terminal_dark";
                break;
            case COLOR_BLIND:
                themeId = "high_contrast_light";
                break;
            case IRC_DARK:
            case GRAPHIC_DARK:
            default:
                themeId = "default_dark";
                break;
        }
        editor.putString(AppSettings.PREF_THEME, themeId);
    }

    private void applySimplePreferences(AppearancePreset preset, SharedPreferences.Editor editor) {
        boolean graphic = preset == AppearancePreset.GRAPHIC_LIGHT
                || preset == AppearancePreset.GRAPHIC_DARK
                || preset == AppearancePreset.SOFT;
        boolean terminal = preset == AppearancePreset.TERMINAL;
        boolean colorBlind = preset == AppearancePreset.COLOR_BLIND;

        String font = terminal ? "monospace" : (colorBlind || preset == AppearancePreset.SOFT)
                ? FONT_ATKINSON_HYPERLEGIBLE_NEXT : "default";
        int fontSize = colorBlind ? 16 : graphic ? 14 : terminal ? 10 : 12;
        boolean botMonochrome = terminal || colorBlind;
        boolean eventMonochrome = terminal || graphic;

        editor.putString(ChatSettings.PREF_FONT, font)
                .putInt(ChatSettings.PREF_FONT_SIZE, fontSize)
                .putString(ChatSettings.PREF_APPBAR_COMPACT_MODE, "auto")
                .putBoolean(AutomatedSenderSettings.PREF_MONOCHROME_BOTS, botMonochrome)
                .putBoolean(EventDisplaySettings.PREF_MONOCHROME_MODE, eventMonochrome)
                .putBoolean(EventDisplaySettings.PREF_MONOCHROME_KICK, eventMonochrome)
                .putBoolean(EventDisplaySettings.PREF_MONOCHROME_QUIT, eventMonochrome)
                .putBoolean(EventDisplaySettings.PREF_MONOCHROME_JOIN_PART, eventMonochrome)
                .putBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, graphic);
        ChatBackgroundSettings.resetPreferences(editor);
    }

    private void applyMessageFormats(AppearancePreset preset, SharedPreferences.Editor editor) {
        boolean graphic = preset == AppearancePreset.GRAPHIC_LIGHT
                || preset == AppearancePreset.GRAPHIC_DARK
                || preset == AppearancePreset.SOFT;
        boolean terminal = preset == AppearancePreset.TERMINAL;
        boolean colorBlind = preset == AppearancePreset.COLOR_BLIND;
        boolean prefix = terminal || colorBlind || preset == AppearancePreset.SOFT;


        MessageBuilder builder = MessageBuilder.getInstance(context);
        int normalLayout = graphic ? 2 : terminal ? 1 : 0;
        CharSequence normal = MessageFormatSettingsActivity.buildPresetMessageFormat(
                context, normalLayout, false, prefix);
        CharSequence mention = MessageFormatSettingsActivity.buildPresetMessageFormat(
                context, normalLayout, true, prefix);
        CharSequence action = MessageFormatSettingsActivity.buildActionPresetMessageFormat(
                context, 0, false, prefix);
        CharSequence actionMention = MessageFormatSettingsActivity
                .buildActionPresetMessageFormat(context, 0, true, prefix);
        CharSequence notice = MessageFormatSettingsActivity.buildNoticePresetMessageFormat(
                context, terminal ? 1 : 0, prefix);

        normal = addSenderStyle(normal, false);
        mention = addSenderStyle(mention, prefix);
        action = addSenderStyle(action, false);
        actionMention = addSenderStyle(actionMention, prefix);
        notice = addSenderStyle(notice, false);

        builder.setMessageFormat(normal);
        builder.setMentionMessageFormat(mention);
        builder.setActionMessageFormat(action);
        builder.setActionMentionMessageFormat(actionMention);
        builder.setNoticeMessageFormat(notice);
        builder.setEventMessageFormat(MessageFormatSettingsActivity
                .buildEventPresetMessageFormat(context, graphic || colorBlind ? 1 : 0));
        // Terminal is intentionally verbose: include the user's host by default in channel events.
        builder.setEventMessageShowHostname(terminal);
        // Leave the Basic opt-in disabled in every built-in visual preset.
        // Terminal, Color Blind and Soft render prefixes through their explicit chips.
        builder.setShowNickPrefixes(false);
        builder.setMessageTimeFormat(colorBlind ? "HH:mm" : terminal ? "[HH:mm:ss]"
                : graphic ? "HH:mm" : "[HH:mm.ss]");
        builder.setMessageAvatars(graphic || colorBlind);
        builder.setMessageCustomAvatars(graphic || colorBlind);
        builder.writeFormats(editor);
    }

    private static CharSequence addSenderStyle(CharSequence source, boolean underline) {
        SpannableString result = new SpannableString(source);
        for (MessageBuilder.MetaChipSpan chip : result.getSpans(0, result.length(),
                MessageBuilder.MetaChipSpan.class)) {
            if (chip.getType() != MessageBuilder.MetaChipSpan.TYPE_SENDER)
                continue;
            int start = result.getSpanStart(chip);
            int end = result.getSpanEnd(chip);
            result.setSpan(new StyleSpan(Typeface.BOLD), start, end,
                    MessageBuilder.FORMAT_SPAN_FLAGS);
            if (underline)
                result.setSpan(new UnderlineSpan(), start, end,
                        MessageBuilder.FORMAT_SPAN_FLAGS);
        }
        return result;
    }

    public static boolean isPresetVisualPreference(String key) {
        if (PREF_APPEARANCE_PRESET.equals(key)
                || ChatSettings.PREF_GLOBAL_FONT_ENABLED.equals(key)
                || ChatSettings.PREF_TEXT_AUTOCORRECT_ENABLED.equals(key)
                || ChatSettings.PREF_SEND_BOX_ALWAYS_MULTILINE.equals(key))
            return false;
        return isAppearancePreference(key);
    }

    public static boolean isAppearancePreference(String key) {
        return AppSettings.PREF_THEME.equals(key) || ThemeAppearance.isVisualPreferenceKey(key);
    }

    public static Class<?> preferenceType(String key) {
        return ThemeAppearance.preferenceType(key);
    }

    static String userPresetId(ThemeInfo theme) {
        return "user:" + theme.uuid;
    }

    public static boolean isUserPresetSelected(Context context, ThemeInfo theme) {
        SharedPreferences prefs = DefaultPreferences.get(context);
        return UserPresetStore.contains(context, theme)
                && ("custom:" + theme.uuid).equals(prefs.getString(AppSettings.PREF_THEME, null))
                && userPresetId(theme).equals(prefs.getString(PREF_APPEARANCE_PRESET, null));
    }

    void closeForTests() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener);
    }
}
