package io.mrarm.irc.config;

import android.content.SharedPreferences;

public final class ReplySwipeSettings {

    public static final String MESSAGE = "message";
    public static final String NICKNAME = "nickname";
    public static final String CUSTOM = "custom";

    private ReplySwipeSettings() {
    }

    public static String getMode(SharedPreferences preferences) {
        String mode = preferences.getString(ChatSettings.PREF_REPLY_SWIPE_MODE, null);
        if (MESSAGE.equals(mode) || NICKNAME.equals(mode) || CUSTOM.equals(mode))
            return mode;
        return preferences.getBoolean(ChatSettings.PREF_REPLY_SWIPE_ENABLED, true) ? MESSAGE : CUSTOM;
    }
}
