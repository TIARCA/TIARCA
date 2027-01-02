package io.mrarm.irc.config;

/**
 * Tracks interface-setting changes that require the visible chat UI to be rebound when the user
 * leaves the Interface settings screen. This is intentionally process-local: if Android kills the
 * process while Settings is open, MainActivity will be recreated from the persisted preferences
 * anyway.
 */
public final class InterfaceSettingsRefreshState {

    private static boolean sRefreshPending;

    private InterfaceSettingsRefreshState() {
    }

    public static synchronized void markRefreshPending() {
        sRefreshPending = true;
    }

    public static synchronized boolean consumeRefreshPending() {
        boolean pending = sRefreshPending;
        sRefreshPending = false;
        return pending;
    }

    public static boolean isRefreshRelevantPreference(String key) {
        return io.mrarm.irc.util.theme.AppearancePresetManager.isAppearancePreference(key)
                || ChatSettings.PREF_STATUS_MESSAGE_MODE.equals(key);
    }
}
