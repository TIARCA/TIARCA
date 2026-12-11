package io.mrarm.irc.identity;

import android.content.Context;
import android.content.SharedPreferences;

import io.mrarm.irc.util.DefaultPreferences;

/** Separate from the user's own IRC login identity settings. */
public final class IdentityArchiveSettings {
    public static final String ENABLED = "identity_archive_enabled";
    public static final String RETENTION = "identity_archive_retention_days";
    public static final int DEFAULT_DAYS = 30;

    private IdentityArchiveSettings() {}

    public static boolean isEnabled(Context context) {
        try {
            return DefaultPreferences.get(context).getBoolean(ENABLED, false);
        } catch (ClassCastException e) {
            return false;
        }
    }

    public static int retentionDays(Context context) {
        try {
            int days = DefaultPreferences.get(context).getInt(RETENTION, DEFAULT_DAYS);
            return validDays(days) ? days : DEFAULT_DAYS;
        } catch (ClassCastException e) {
            return DEFAULT_DAYS;
        }
    }

    public static boolean validDays(int days) {
        return days == 7 || days == 14 || days == 30;
    }

    public static void setEnabled(Context context, boolean enabled) {
        DefaultPreferences.get(context).edit().putBoolean(ENABLED, enabled).apply();
        IdentityArchive.invalidatePending();
    }

    public static void setRetentionDays(Context context, int days) {
        if (!validDays(days)) throw new IllegalArgumentException("Invalid retention");
        DefaultPreferences.get(context).edit().putInt(RETENTION, days).apply();
        IdentityArchive.invalidateModerationEvidence();
    }
}
