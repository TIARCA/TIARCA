package io.mrarm.irc.util.theme;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Arrays;
import java.util.function.Function;
import java.util.function.BiConsumer;

import io.mrarm.irc.config.AutomatedSenderSettings;
import io.mrarm.irc.config.ChatBackgroundSettings;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.EventDisplaySettings;
import io.mrarm.irc.config.MessageFormatSettings;
import io.mrarm.irc.config.RightClockSettings;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.setting.ListWithCustomSetting;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.util.FilePersistence;
import io.mrarm.irc.util.MessageBuilder;

/** Bridges sectioned portable-preset data and the interface preferences used by the app. */
final class ThemeAppearance {

    private static final String ASSET_DIR = "assets";
    private static final String BACKGROUND_ASSET_PATH = ThemeArchive.ASSET_PREFIX + "background";

    private ThemeAppearance() {}

    // One typed binding per portable preference; historical defaults are
    // independent of the current application defaults used during capture.
    private static final class ChatPreference<T> {
        final String key;
        final T legacy;
        final boolean declaredDefault;
        final Function<ThemeInfo.ChatSection,T> get;
        final BiConsumer<ThemeInfo.ChatSection,T> set;

        ChatPreference(String key,T legacy,boolean declaredDefault,
                       Function<ThemeInfo.ChatSection,T> get,BiConsumer<ThemeInfo.ChatSection,T> set) {
            this.key=key;this.legacy=legacy;this.declaredDefault=declaredDefault;
            this.get=get;this.set=set;
        }

        @SuppressWarnings("unchecked")
        void capture(SharedPreferences prefs,ThemeInfo.ChatSection chat) {
            Object value=declaredDefault?SettingsHelper.getDefaultValue(key):legacy;
            if(legacy instanceof Integer)
                value=prefs.getInt(key,value instanceof Integer?(Integer)value:-1);
            else value=prefs.getBoolean(key,value instanceof Boolean&&(Boolean)value);
            set.accept(chat,(T)value);
        }

        void apply(SharedPreferences.Editor editor,ThemeInfo.ChatSection chat) {
            T value=get.apply(chat);
            if(value instanceof Integer)editor.putInt(key,(Integer)value);
            else if(value instanceof Boolean)editor.putBoolean(key,(Boolean)value);
        }

        boolean migrate(ThemeInfo.ChatSection chat) {
            if(get.apply(chat)!=null)return false;
            set.accept(chat,legacy);
            return true;
        }
    }

    private static final List<ChatPreference<?>> CHAT=Arrays.asList(
            new ChatPreference<>(ChatSettings.PREF_FONT_SIZE,12,true,c->c.fontSize,(c,v)->c.fontSize=v),
            new ChatPreference<>(ChatSettings.PREF_GLOBAL_FONT_ENABLED,false,true,c->c.globalFontEnabled,(c,v)->c.globalFontEnabled=v),
            new ChatPreference<>(ChatSettings.PREF_TEXT_AUTOCORRECT_ENABLED,true,true,c->c.textAutocorrectEnabled,(c,v)->c.textAutocorrectEnabled=v),
            new ChatPreference<>(ChatSettings.PREF_SEND_BOX_ALWAYS_MULTILINE,false,true,c->c.sendBoxAlwaysMultiline,(c,v)->c.sendBoxAlwaysMultiline=v),
            new ChatPreference<>(AutomatedSenderSettings.PREF_MONOCHROME_BOTS,false,false,c->c.monochromeBots,(c,v)->c.monochromeBots=v),
            new ChatPreference<>(MessageFormatSettings.PREF_MESSAGE_AVATARS,false,false,c->c.messageAvatars,(c,v)->c.messageAvatars=v),
            new ChatPreference<>(MessageFormatSettings.PREF_MESSAGE_CUSTOM_AVATARS,false,false,c->c.customAvatars,(c,v)->c.customAvatars=v),
            new ChatPreference<>(EventDisplaySettings.PREF_MONOCHROME_MODE,false,false,c->c.monochromeModeEvents,(c,v)->c.monochromeModeEvents=v),
            new ChatPreference<>(EventDisplaySettings.PREF_MONOCHROME_KICK,false,false,c->c.monochromeKickEvents,(c,v)->c.monochromeKickEvents=v),
            new ChatPreference<>(EventDisplaySettings.PREF_MONOCHROME_QUIT,false,false,c->c.monochromeQuitEvents,(c,v)->c.monochromeQuitEvents=v),
            new ChatPreference<>(EventDisplaySettings.PREF_MONOCHROME_JOIN_PART,false,false,c->c.monochromeJoinPartEvents,(c,v)->c.monochromeJoinPartEvents=v));

    static boolean migrateChatPreferences(ThemeInfo.ChatSection chat) {
        boolean changed=false;
        for(ChatPreference<?> field:CHAT)changed|=field.migrate(chat);
        return changed;
    }

    private static final class Format {
        final String key;
        final Function<ThemeInfo.MessageLayoutSection,String> get;
        final BiConsumer<ThemeInfo.MessageLayoutSection,String> set;
        final Function<MessageBuilder,CharSequence> capture;
        final BiConsumer<MessageBuilder,CharSequence> apply;
        final Function<Context,CharSequence> fallback;

        Format(String key,Function<ThemeInfo.MessageLayoutSection,String> get,
               BiConsumer<ThemeInfo.MessageLayoutSection,String> set,
               Function<MessageBuilder,CharSequence> capture,BiConsumer<MessageBuilder,CharSequence> apply,
               Function<Context,CharSequence> fallback) {
            this.key=key;this.get=get;this.set=set;
            this.capture=capture;this.apply=apply;this.fallback=fallback;
        }
    }

    private static final List<Format> FORMATS=Arrays.asList(
            new Format(MessageFormatSettings.PREF_MESSAGE_FORMAT,l->l.normal,(l,v)->l.normal=v,
                    MessageBuilder::getMessageFormat,MessageBuilder::setMessageFormat,MessageBuilder::buildDefaultMessageFormat),
            new Format(MessageFormatSettings.PREF_MESSAGE_FORMAT_MENTION,l->l.mention,(l,v)->l.mention=v,
                    MessageBuilder::getMentionMessageFormat,MessageBuilder::setMentionMessageFormat,MessageBuilder::buildDefaultMentionMessageFormat),
            new Format(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION,l->l.action,(l,v)->l.action=v,
                    MessageBuilder::getActionMessageFormat,MessageBuilder::setActionMessageFormat,MessageBuilder::buildDefaultActionMessageFormat),
            new Format(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION_MENTION,l->l.actionMention,(l,v)->l.actionMention=v,
                    MessageBuilder::getActionMentionMessageFormat,MessageBuilder::setActionMentionMessageFormat,MessageBuilder::buildDefaultActionMentionMessageFormat),
            new Format(MessageFormatSettings.PREF_MESSAGE_FORMAT_NOTICE,l->l.notice,(l,v)->l.notice=v,
                    MessageBuilder::getNoticeMessageFormat,MessageBuilder::setNoticeMessageFormat,MessageBuilder::buildDefaultNoticeMessageFormat),
            new Format(MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT,l->l.event,(l,v)->l.event=v,
                    MessageBuilder::getEventMessageFormat,MessageBuilder::setEventMessageFormat,MessageBuilder::buildDefaultEventMessageFormat));

    static boolean migrateFormats(Context context,ThemeInfo.MessageLayoutSection layout) {
        boolean changed=false;
        for(Format format:FORMATS)if(format.get.apply(layout)==null) {
            format.set.accept(layout,serialize(format.fallback.apply(context)));
            changed=true;
        }
        return changed;
    }

    static void capture(Context context, ThemeInfo theme) {
        SharedPreferences prefs = DefaultPreferences.get(context);
        theme.formatVersion = ThemeArchive.FORMAT_VERSION;
        if (theme.assets == null)
            theme.assets = new HashMap<>();

        ThemeInfo.UiSection ui = new ThemeInfo.UiSection();
        ui.appearancePreset = AppearancePreset.fromId(prefs.getString(
                AppearancePresetManager.PREF_APPEARANCE_PRESET, null)).getId();
        ui.appBarCompactMode = getStringPreference(prefs, ChatSettings.PREF_APPBAR_COMPACT_MODE);
        theme.ui = ui;

        ThemeInfo.ChatSection chat = new ThemeInfo.ChatSection();
        chat.font = getStringPreference(prefs, ChatSettings.PREF_FONT);
        for(ChatPreference<?> field:CHAT)field.capture(prefs,chat);
        chat.backgroundType = ChatBackgroundSettings.getType(context);
        chat.backgroundScale = ChatBackgroundSettings.getScale(context);
        chat.backgroundZoom = ChatBackgroundSettings.getZoom(context);
        chat.backgroundFocusX = ChatBackgroundSettings.getFocusX(context);
        chat.backgroundFocusY = ChatBackgroundSettings.getFocusY(context);
        chat.backgroundOpacity = ChatBackgroundSettings.getOpacity(context);
        chat.backgroundColor = ChatBackgroundSettings.hasCustomColor(context)
                ? prefs.getInt(ChatBackgroundSettings.PREF_COLOR, 0) : null;
        theme.chat = chat;

        theme.assets.remove(ThemeInfo.ASSET_FONT);
        if (ListWithCustomSetting.isPrefCustomValue(chat.font)) {
            String originalName = ListWithCustomSetting.getPrefCustomValue(chat.font);
            File source = ListWithCustomSetting.getCustomFile(
                    context, ChatSettings.PREF_FONT, originalName);
            if (source != null && source.isFile()) {
                String ext = extensionOf(source.getName());
                chat.fontAsset = ThemeArchive.ASSET_PREFIX + "font" +
                        (ext.isEmpty() ? "" : "." + ext);
                theme.assets.put(ThemeInfo.ASSET_FONT, chat.fontAsset);
                if (theme.uuid != null) {
                    try {
                        copyFile(source, getThemeAssetFile(context, theme, chat.fontAsset));
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        theme.assets.remove(ThemeInfo.ASSET_CHAT_BACKGROUND);
        if (ChatBackgroundSettings.TYPE_IMAGE.equals(chat.backgroundType)
                && ChatBackgroundSettings.hasImage(context)) {
            theme.assets.put(ThemeInfo.ASSET_CHAT_BACKGROUND, BACKGROUND_ASSET_PATH);
            if (theme.uuid != null) {
                try {
                    copyFile(ChatBackgroundSettings.getImageFile(context),
                            getThemeAssetFile(context, theme, BACKGROUND_ASSET_PATH));
                } catch (IOException ignored) {
                }
            }
        } else if (ChatBackgroundSettings.TYPE_IMAGE.equals(chat.backgroundType)) {
            // Never serialize an image mode without an actual image asset.
            chat.backgroundType = ChatBackgroundSettings.TYPE_COLOR;
        }

        MessageBuilder builder = MessageBuilder.getInstance(context);
        ThemeInfo.MessageLayoutSection layout = new ThemeInfo.MessageLayoutSection();
        for(Format format:FORMATS)format.set.accept(layout,serialize(format.capture.apply(builder)));
        layout.eventHostname = builder.getEventMessageShowHostname();
        layout.showNickPrefixes = builder.getShowNickPrefixes();
        layout.timeFormat = builder.getMessageTimeFormat().toPattern();
        // Legacy compatibility only: old TIARCA versions still read this field. The current
        // renderer always aligns a left-side clock automatically, so new presets advertise the
        // safe legacy value without treating it as a user preference.
        layout.timeFixedWidth = true;
        layout.timeRight = RightClockSettings.isEnabled(context);
        theme.messageLayout = layout;
    }

    static void apply(Context context, ThemeInfo theme) {
        apply(context, theme, null);
    }

    static void apply(Context context, ThemeInfo theme, String themeKey) {
        // Applying an old supported preset must never inherit unrelated state from this device.
        ThemePresetMigrator.migrate(context, theme);

        SharedPreferences prefs = DefaultPreferences.get(context);
        SharedPreferences.Editor editor = prefs.edit();
        String appearancePreset = theme.ui == null ? null : theme.ui.appearancePreset;

        if (theme.ui != null && theme.ui.appBarCompactMode != null)
            editor.putString(ChatSettings.PREF_APPBAR_COMPACT_MODE,
                    theme.ui.appBarCompactMode);

        if (theme.chat != null) {
            for(ChatPreference<?> field:CHAT)field.apply(editor,theme.chat);
            if (theme.chat.backgroundType != null)
                editor.putString(ChatBackgroundSettings.PREF_TYPE, theme.chat.backgroundType);
            if (theme.chat.backgroundColor != null)
                editor.putInt(ChatBackgroundSettings.PREF_COLOR, theme.chat.backgroundColor);
            else
                editor.remove(ChatBackgroundSettings.PREF_COLOR);
            if (theme.chat.backgroundScale != null)
                editor.putString(ChatBackgroundSettings.PREF_SCALE, theme.chat.backgroundScale);
            if (theme.chat.backgroundZoom != null)
                editor.putFloat(ChatBackgroundSettings.PREF_ZOOM, theme.chat.backgroundZoom);
            if (theme.chat.backgroundFocusX != null)
                editor.putFloat(ChatBackgroundSettings.PREF_FOCUS_X, theme.chat.backgroundFocusX);
            if (theme.chat.backgroundFocusY != null)
                editor.putFloat(ChatBackgroundSettings.PREF_FOCUS_Y, theme.chat.backgroundFocusY);
            if (theme.chat.backgroundOpacity != null)
                editor.putInt(ChatBackgroundSettings.PREF_OPACITY, theme.chat.backgroundOpacity);
            if (theme.chat.font != null) {
                if (ListWithCustomSetting.isPrefCustomValue(theme.chat.font)) {
                    if (restoreCustomFont(context, theme))
                        editor.putString(ChatSettings.PREF_FONT, theme.chat.font);
                    else
                        editor.putString(ChatSettings.PREF_FONT, "default");
                } else {
                    editor.putString(ChatSettings.PREF_FONT, theme.chat.font);
                }
            }
        }
        boolean image = restoreBackground(context, theme, editor);

        ThemeInfo.MessageLayoutSection layout = theme.messageLayout;
        if (layout != null) {
            MessageBuilder builder = MessageBuilder.getInstance(context);
            for(Format format:FORMATS)
                format.apply.accept(builder, readFormat(context, format, layout));
            if (layout.eventHostname != null)
                builder.setEventMessageShowHostname(layout.eventHostname);
            // Older exported presets have no field: preserve opt-in semantics.
            builder.setShowNickPrefixes(Boolean.TRUE.equals(layout.showNickPrefixes));
            if (layout.timeFormat != null) {
                try {
                    builder.setMessageTimeFormat(layout.timeFormat);
                } catch (IllegalArgumentException ignored) {
                    builder.setMessageTimeFormat("[HH:mm.ss]");
                }
            }
            // timeFixedWidth is deliberately ignored. It remains in ThemeInfo only so that old
            // preset files can still be parsed and new files remain friendly to old app versions.
            // saveFormats also writes the builder's avatar flags. Synchronize
            // them with the applied preferences before publishing formats.
            if (theme.chat != null) {
                builder.setMessageAvatars(theme.chat.messageAvatars == null
                        ? prefs.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, false) : theme.chat.messageAvatars);
                builder.setMessageCustomAvatars(theme.chat.customAvatars == null
                        ? prefs.getBoolean(MessageFormatSettings.PREF_MESSAGE_CUSTOM_AVATARS, false) : theme.chat.customAvatars);
            }
            builder.writeFormats(editor);
            if (layout.timeRight != null)
                editor.putBoolean(RightClockSettings.PREF_MESSAGE_TIME_RIGHT, layout.timeRight);
        }

        if (themeKey != null) {
            editor.putString(io.mrarm.irc.config.AppSettings.PREF_THEME, themeKey);
            appearancePreset = UserPresetStore.contains(context, theme)
                    ? AppearancePresetManager.userPresetId(theme) : AppearancePreset.CUSTOM.getId();
        }
        if (appearancePreset != null)
            editor.putString(AppearancePresetManager.PREF_APPEARANCE_PRESET, appearancePreset);
        AppearancePresetManager.publish(prefs,editor);
        if (!image) ChatBackgroundSettings.clearImages(context);
    }

    /** Opens every currently available asset declared by the generic manifest. */
    static Map<String, InputStream> openAssetsForExport(Context context, ThemeInfo theme)
            throws IOException {
        if (theme == null)
            return Collections.emptyMap();
        Map<String, InputStream> result = new LinkedHashMap<>();
        for (String path : ThemeArchive.getDeclaredAssetPaths(theme)) {
            File source = null;
            if (theme.uuid != null) {
                File stored = getThemeAssetFile(context, theme, path);
                if (stored.isFile())
                    source = stored;
            }
            if (source == null && theme.chat != null && path.equals(theme.chat.fontAsset)
                    && ListWithCustomSetting.isPrefCustomValue(theme.chat.font)) {
                String name = ListWithCustomSetting.getPrefCustomValue(theme.chat.font);
                File active = ListWithCustomSetting.getCustomFile(
                        context, ChatSettings.PREF_FONT, name);
                if (active != null && active.isFile())
                    source = active;
            }
            if (source == null && theme.assets != null
                    && path.equals(theme.assets.get(ThemeInfo.ASSET_CHAT_BACKGROUND))) {
                File active = ChatBackgroundSettings.getImageFile(context);
                if (active.isFile())
                    source = active;
            }
            if (source != null)
                result.put(path, new FileInputStream(source));
        }
        return result;
    }

    /** Stores all declared imported assets under this preset's private asset directory. */
    static void storeImportedAssets(Context context, ThemeInfo theme, Map<String, byte[]> assets)
            throws IOException {
        if (assets == null || assets.isEmpty() || theme == null || theme.uuid == null)
            return;
        for (Map.Entry<String, byte[]> entry : assets.entrySet()) {
            if (entry.getValue() == null)
                continue;
            File destination = getThemeAssetFile(context, theme, entry.getKey());
            try (InputStream in = new java.io.ByteArrayInputStream(entry.getValue())) {
                replaceAsset(in, destination);
            }
        }
    }

    static void deleteAssets(Context context, ThemeInfo theme) {
        if (theme == null || theme.uuid == null)
            return;
        FilePersistence.cleanupTree(new File(new File(context.getFilesDir(), "themes/" + ASSET_DIR),
                theme.uuid.toString()));
    }

    static boolean isVisualPreferenceKey(String key) {
        return preferenceType(key) != null;
    }

    static Class<?> preferenceType(String key) {
        if (key == null) return null;
        for (ChatPreference<?> field : CHAT) if (field.key.equals(key)) return field.legacy.getClass();
        for (Format format : FORMATS) if (format.key.equals(key)) return String.class;
        switch (key) {
            case AppearancePresetManager.PREF_APPEARANCE_PRESET:
            case ChatSettings.PREF_FONT:
            case ChatSettings.PREF_APPBAR_COMPACT_MODE:
            case ChatBackgroundSettings.PREF_TYPE:
            case ChatBackgroundSettings.PREF_SCALE:
            case MessageFormatSettings.PREF_MESSAGE_TIME_FORMAT: return String.class;
            case ChatBackgroundSettings.PREF_ZOOM:
            case ChatBackgroundSettings.PREF_FOCUS_X:
            case ChatBackgroundSettings.PREF_FOCUS_Y: return Float.class;
            case ChatBackgroundSettings.PREF_COLOR:
            case ChatBackgroundSettings.PREF_OPACITY: return Integer.class;
            case ChatBackgroundSettings.PREF_IMAGE_REVISION: return Long.class;
            case MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT_HOSTNAME:
            case MessageFormatSettings.PREF_SHOW_NICK_PREFIXES:
            case RightClockSettings.PREF_MESSAGE_TIME_RIGHT: return Boolean.class;
            default: return null;
        }
    }

    private static boolean restoreBackground(Context context, ThemeInfo theme,
                                             SharedPreferences.Editor editor) {
        if (theme.chat == null || !ChatBackgroundSettings.TYPE_IMAGE.equals(theme.chat.backgroundType))
            return false;
        String path = theme.assets == null ? null : theme.assets.get(ThemeInfo.ASSET_CHAT_BACKGROUND);
        if (path != null && theme.uuid != null) {
            try {
                ChatBackgroundSettings.restoreImage(context, getThemeAssetFile(context, theme, path), editor);
                return true;
            } catch (IOException ignored) { }
        }
        editor.putString(ChatBackgroundSettings.PREF_TYPE, ChatBackgroundSettings.TYPE_COLOR);
        return false;
    }

    private static boolean restoreCustomFont(Context context, ThemeInfo theme) {
        if (theme.chat == null || theme.chat.fontAsset == null || theme.uuid == null)
            return false;
        String originalName = ListWithCustomSetting.getPrefCustomValue(theme.chat.font);
        if (originalName == null)
            return false;
        File destination = ListWithCustomSetting.getCustomFile(
                context, ChatSettings.PREF_FONT, originalName);
        if (destination == null)
            return false;
        try {
            File source = getThemeAssetFile(context, theme, theme.chat.fontAsset);
            if (!source.isFile())
                return false;
            copyFile(source, destination);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static File getThemeAssetFile(Context context, ThemeInfo theme, String archiveEntry)
            throws IOException {
        String safeEntry = ThemeArchive.sanitizeAssetEntry(archiveEntry);
        String name = safeEntry.substring(ThemeArchive.ASSET_PREFIX.length());
        File themeDir = new File(new File(context.getFilesDir(), "themes/" + ASSET_DIR),
                theme.uuid.toString());
        return new File(themeDir, name);
    }

    private static String serialize(CharSequence value) {
        return SettingsHelper.getGson().toJson(MessageBuilder.spannableToJson(value));
    }

    private static CharSequence readFormat(Context context, Format format,
                                           ThemeInfo.MessageLayoutSection layout) {
        try {
            JsonObject object = SettingsHelper.getGson().fromJson(format.get.apply(layout), JsonObject.class);
            if (object != null) return MessageBuilder.spannableFromJson(context, object);
        } catch (RuntimeException ignored) { }
        return format.fallback.apply(context);
    }

    private static String getStringPreference(SharedPreferences prefs, String key) {
        Object defaultValue = SettingsHelper.getDefaultValue(key);
        String fallback = defaultValue instanceof String ? (String) defaultValue : null;
        return prefs.getString(key, fallback);
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? "" : name.substring(dot + 1);
    }

    private static void copyFile(File source, File destination) throws IOException {
        try (FileInputStream in = new FileInputStream(source)) {
            replaceAsset(in, destination);
        }
    }

    private static void replaceAsset(InputStream input, File destination) throws IOException {
        FilePersistence.replaceStream(destination,input,ThemeArchive.MAX_ASSET_BYTES,"Theme entry too large");
    }

}
