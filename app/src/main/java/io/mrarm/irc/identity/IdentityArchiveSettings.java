package io.mrarm.irc.identity;

import android.content.Context;
import android.content.SharedPreferences;

import io.mrarm.irc.util.DefaultPreferences;

/** Separate from the user's own IRC login identity settings. */
public final class IdentityArchiveSettings {
    public static final String ENABLED = "identity_archive_enabled";
    public static final String RETENTION = "identity_archive_retention_days";
    public static final String SIZE_LIMIT_MB = "identity_archive_size_limit_mb";
    public static final String EXPIRY_DAYS = "identity_archive_expiry_days";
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

    public static int sizeLimitMb(Context context) {
        try {
            int value=DefaultPreferences.get(context).getInt(SIZE_LIMIT_MB,0);
            return value>=0&&value<=1048576?value:0;
        } catch(ClassCastException e) {return 0;}
    }

    public static void setSizeLimitMb(Context context,int value) {
        if(value<0||value>1048576)throw new IllegalArgumentException("Invalid archive size limit");
        DefaultPreferences.get(context).edit().putInt(SIZE_LIMIT_MB,value).apply();
    }

    public static int expiryDays(Context context) {
        try {
            int days=DefaultPreferences.get(context).getInt(EXPIRY_DAYS,0);
            return days>=0&&days<=36500?days:0;
        } catch(ClassCastException e) {return 0;}
    }

    public static void setExpiryDays(Context context,int days) {
        if(days<0||days>36500)throw new IllegalArgumentException("Invalid archive expiry");
        DefaultPreferences.get(context).edit().putInt(EXPIRY_DAYS,days).apply();
    }

    public static long archiveCutoff(Context context,long now) {
        int days=expiryDays(context);
        return days==0?0:Math.max(0,now-days*86_400_000L);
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
