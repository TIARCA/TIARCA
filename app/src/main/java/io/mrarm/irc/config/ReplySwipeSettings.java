package io.mrarm.irc.config;

import android.content.SharedPreferences;

public final class ReplySwipeSettings {

    public static final String MESSAGE = "message";
    public static final String NICKNAME = "nickname";
    public static final String CUSTOM = "custom";

    private ReplySwipeSettings() {
    }

    /** Convert the explicitly stored old global mode into independent actions once.
     *  With no legacy settings, the generated defaults apply to fresh installs.
     *  Removing the legacy keys also makes reset and imported backups deterministic.
     */
    public static synchronized void migrateLegacyIfNeeded(SharedPreferences preferences) {
        if (!preferences.contains(ChatSettings.PREF_REPLY_SWIPE_MODE)
                && !preferences.contains(ChatSettings.PREF_REPLY_SWIPE_ENABLED))
            return;
        String mode = getMode(preferences);
        SharedPreferences.Editor editor = preferences.edit();
        migrateNickname(preferences, editor, ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION,
                "mention", NICKNAME.equals(mode));
        migrateNickname(preferences, editor, ChatSettings.PREF_NICK_SWIPE_LEFT_CHANNEL_ACTION,
                "whois", false);
        migrateNickname(preferences, editor, ChatSettings.PREF_NICK_SWIPE_RIGHT_PRIVATE_ACTION,
                "copy", NICKNAME.equals(mode));
        migrateNickname(preferences, editor, ChatSettings.PREF_NICK_SWIPE_LEFT_PRIVATE_ACTION,
                "whois", false);
        if (MESSAGE.equals(mode)) {
            if (!preferences.contains(ChatSettings.PREF_BODY_SWIPE_RIGHT_CHANNEL_ACTION))
                editor.putString(ChatSettings.PREF_BODY_SWIPE_RIGHT_CHANNEL_ACTION, "reply");
            if (!preferences.contains(ChatSettings.PREF_BODY_SWIPE_RIGHT_PRIVATE_ACTION))
                editor.putString(ChatSettings.PREF_BODY_SWIPE_RIGHT_PRIVATE_ACTION, "reply");
        }
        editor.remove(ChatSettings.PREF_REPLY_SWIPE_MODE)
                .remove(ChatSettings.PREF_REPLY_SWIPE_ENABLED).apply();
    }

    private static void migrateNickname(SharedPreferences prefs, SharedPreferences.Editor editor,
                                       String key, String oldDefault, boolean wasReply) {
        if (wasReply)
            editor.putString(key, "reply");
        else if (!prefs.contains(key))
            editor.putString(key, oldDefault);
    }

    public static String getMode(SharedPreferences preferences) {
        String mode = preferences.getString(ChatSettings.PREF_REPLY_SWIPE_MODE, null);
        if (MESSAGE.equals(mode) || NICKNAME.equals(mode) || CUSTOM.equals(mode))
            return mode;
        return preferences.getBoolean(ChatSettings.PREF_REPLY_SWIPE_ENABLED, true) ? MESSAGE : CUSTOM;
    }
}
