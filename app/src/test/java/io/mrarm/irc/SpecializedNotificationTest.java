package io.mrarm.irc;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import androidx.core.app.NotificationCompat;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import java.util.UUID;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class SpecializedNotificationTest {
    @Test public void monitorTagsDoNotCollideForSameHashOrDifferentServers() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        assertEquals("Aa".hashCode(), "BB".hashCode());
        assertNotEquals(MonitoredUsersNotificationManager.notificationTag(first, "Aa"),
                MonitoredUsersNotificationManager.notificationTag(first, "BB"));
        assertNotEquals(MonitoredUsersNotificationManager.notificationTag(first, "Aa"),
                MonitoredUsersNotificationManager.notificationTag(second, "Aa"));
    }

    @Test public void dccSummaryTracksMembershipAndPermissionDenial() {
        Application context = ApplicationProvider.getApplicationContext();
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        DCCNotificationManager manager = new DCCNotificationManager(context);
        ReflectionHelpers.callInstanceMethod(manager, "createNotificationChannel");
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, "DCCTransfers")
                .setSmallIcon(R.drawable.ic_notification_tiarca);
        int first = DCCNotificationManager.DCC_NOTIFICATION_ID_START;
        int second = first + 1;
        publish(manager, first, builder);
        publish(manager, second, builder);
        shadowOf(android.os.Looper.getMainLooper()).idle();
        android.app.NotificationManager system = context.getSystemService(android.app.NotificationManager.class);
        org.robolectric.shadows.ShadowNotificationManager notifications = shadowOf(system);
        assertNotNull(notifications.getNotification(DCCNotificationManager.DCC_SUMMARY_NOTIFICATION_ID));
        assertEquals(3, notifications.size());
        ReflectionHelpers.callInstanceMethod(manager, "cancelNotification",
                ReflectionHelpers.ClassParameter.from(Integer.class, first));
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(2, notifications.size());
        shadowOf(context).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        publish(manager, first, builder);
        java.util.Map<?, ?> displayed = ReflectionHelpers.getField(manager, "mDisplayedNotificationIds");
        assertFalse(displayed.containsKey(first));
        ReflectionHelpers.callInstanceMethod(manager, "cancelNotification",
                ReflectionHelpers.ClassParameter.from(Integer.class, second));
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(0, notifications.size());
    }

    private static void publish(DCCNotificationManager manager, int id, NotificationCompat.Builder builder) {
        ReflectionHelpers.callInstanceMethod(manager, "publishNotification",
                ReflectionHelpers.ClassParameter.from(int.class, id),
                ReflectionHelpers.ClassParameter.from(Object.class, new Object()),
                ReflectionHelpers.ClassParameter.from(NotificationCompat.Builder.class, builder));
    }

    @Test public void invalidDccReceiverActionsDoNotStartManager() {
        Context context = ApplicationProvider.getApplicationContext();
        DCCNotificationManager.ActionReceiver receiver = new DCCNotificationManager.ActionReceiver();
        receiver.onReceive(context, null);
        receiver.onReceive(context, new Intent());
        receiver.onReceive(context, new Intent().putExtra("type", "invalid"));
    }
}
