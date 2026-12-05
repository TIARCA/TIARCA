package io.mrarm.irc.lua;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import io.mrarm.irc.R;
import io.mrarm.irc.util.DefaultPreferences;

/** Main-process, opt-in notification for automatic script deactivation. */
final class LuaFailureNotifications {
    private static final String PREF = "lua_notify_script_failure";
    private static final String CHANNEL = "lua_script_errors";

    private LuaFailureNotifications() { }

    static boolean isEnabled(Context context) {
        return DefaultPreferences.get(context).getBoolean(PREF, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        DefaultPreferences.get(context).edit().putBoolean(PREF, enabled).apply();
    }

    static void post(Context context, String scriptId, String name, String reason) {
        // Notification delivery is best-effort and must never disrupt IRC or Lua cleanup.
        try {
            if (!isEnabled(context)) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) return;

            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null || !manager.areNotificationsEnabled()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel channel = new NotificationChannel(CHANNEL,
                        context.getString(R.string.lua_scripts_failure_channel),
                        NotificationManager.IMPORTANCE_HIGH);
                channel.setGroup(io.mrarm.irc.NotificationManager.getSystemNotificationChannelGroup(context));
                manager.createNotificationChannel(channel);
            }
            Intent open = new Intent(context, LuaScriptsActivity.class);
            PendingIntent tap = PendingIntent.getActivity(context, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String body = context.getString(R.string.lua_scripts_failure_body, name, reason);
            NotificationCompat.Builder notification = new NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification_tiarca)
                    .setContentTitle(context.getString(R.string.lua_scripts_failure_title))
                    .setContentText(body)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_ERROR)
                    .setContentIntent(tap)
                    .setAutoCancel(true);
            // Separate stable tag per script, with no collision with IRC message notifications.
            manager.notify("lua_failure:" + scriptId, 0, notification.build());
        } catch (RuntimeException error) {
            Log.w("LuaFailureNotifications", "Could not post script failure notification", error);
        }
    }
}
