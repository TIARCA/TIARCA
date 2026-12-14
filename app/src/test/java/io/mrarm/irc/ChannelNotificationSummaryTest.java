package io.mrarm.irc;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.MessagePrefix;
import io.mrarm.irc.config.ServerConfigData;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import java.util.ArrayList;
import java.util.Date;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChannelNotificationSummaryTest {
    @Test public void lateInitialCounterCannotUndoReadAndServerTabIsMemoryOnly() {
        Context context = ApplicationProvider.getApplicationContext();
        ServerConnectionManager connections = new ServerConnectionManager(context);
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.randomUUID();
        config.name = "counter-test";
        ServerConnectionInfo connection = new ServerConnectionInfo(connections, config, null, null,
                new ArrayList<>());
        ChannelNotificationManager channel = new ChannelNotificationManager(connection, "#room");
        synchronized (channel) {
            // Force the pending-load state to exercise the exact race regardless
            // of whether the real background read has already completed.
            ReflectionHelpers.setField(channel, "mInitialCounterPending", true);
            channel.clearUnreadMessages();
            channel.addUnreadMessage(null);
            channel.onChannelCounterResult(config.uuid, "#room", 9, null);
            assertEquals(1, channel.getUnreadMessageCount());
            assertNull(channel.getFirstUnreadMessage());
        }

        ChannelNotificationManager server = new ChannelNotificationManager(connection, null);
        server.addUnreadMessage(null);
        assertEquals(1, server.getUnreadMessageCount());
        server.clearUnreadMessages();
        server.onChannelCounterResult(config.uuid, null, 7, null);
        assertEquals(0, server.getUnreadMessageCount());
    }

    @Test public void initialCounterAppliedOnlyOnce() {
        Context context = ApplicationProvider.getApplicationContext();
        ServerConnectionManager connections = new ServerConnectionManager(context);
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.randomUUID();
        config.name = "initial-counter-test";
        ServerConnectionInfo connection = new ServerConnectionInfo(connections, config, null, null,
                new ArrayList<>());
        ChannelNotificationManager channel = new ChannelNotificationManager(connection, "#room");
        synchronized (channel) {
            ReflectionHelpers.setField(channel, "mInitialCounterPending", true);
            ReflectionHelpers.setField(channel, "mUnreadMessageCount", 2);
            channel.onChannelCounterResult(config.uuid, "#room", 4, null);
            channel.onChannelCounterResult(config.uuid, "#room", 4, null);
            assertEquals(6, channel.getUnreadMessageCount());
        }
    }

    @Test public void summaryUsesPostedMessageAndCannotBeRevivedAfterRetirement() {
        Context context = ApplicationProvider.getApplicationContext();
        ServerConnectionManager connections = new ServerConnectionManager(context);
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.randomUUID();
        config.name = "test";
        ServerConnectionInfo connection = new ServerConnectionInfo(connections, config, null, null,
                new ArrayList<>());
        // null channel avoids asynchronous counter loading for the test.
        ChannelNotificationManager channel = connection.getNotificationManager().getChannelManager(null, true);
        MessageInfo next = new MessageInfo(new MessagePrefix("nick!user@host").toSenderInfo(null, null),
                new Date(), "new message", MessageInfo.MessageType.NORMAL);
        assertTrue(channel.addNotificationMessage(next, null));
        assertNull(channel.summarySnapshot()); // queued but not posted
        ChannelNotificationManager.NotificationMessage posted =
                new ChannelNotificationManager.NotificationMessage(null, "nick", "posted");
        ReflectionHelpers.setField(channel, "mShowingNotification", true);
        ReflectionHelpers.setField(channel, "mPostedChannelId", "test-channel");
        ReflectionHelpers.setField(channel, "mPostedMessage", posted);
        ChannelNotificationManager.SummarySnapshot snapshot = channel.summarySnapshot();
        assertSame(posted, snapshot.message);
        assertEquals("test-channel", snapshot.channelId);
        channel.onNotificationDismissed();
        assertNull(channel.summarySnapshot());
        assertSame(posted, snapshot.message);
        channel.retire(context);
        assertFalse(channel.addNotificationMessage(next, null));
        assertNull(channel.summarySnapshot());
    }

    @Test public void malformedNotificationActionsAreIgnored() {
        Context context = ApplicationProvider.getApplicationContext();
        ChannelNotificationManager.NotificationActionReceiver receiver =
                new ChannelNotificationManager.NotificationActionReceiver();
        receiver.onReceive(context, null);
        receiver.onReceive(context, new android.content.Intent());
        receiver.onReceive(context, new android.content.Intent().putExtra("action", "reply"));
        receiver.onReceive(context, new android.content.Intent().putExtra("action", "dismiss")
                .putExtra("server_uuid", "invalid"));
        receiver.onReceive(context, new android.content.Intent().putExtra("action", "reply")
                .putExtra("all_servers", true));
    }

    @Test public void dismissingSummaryKeepsConversationManagerAndUnreadState() {
        Context context = ApplicationProvider.getApplicationContext();
        ServerConnectionManager connections = new ServerConnectionManager(context);
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.randomUUID();
        config.name = "dismiss-summary-test";
        ServerConnectionInfo connection = new ServerConnectionInfo(connections, config, null, null,
                new ArrayList<>());
        ChannelNotificationManager channel = connection.getNotificationManager().getChannelManager(null, true);
        channel.addUnreadMessage(null);
        NotificationManager.getInstance().dismissAllNotifications(context, connection);
        assertSame(channel, connection.getNotificationManager().getChannelManager(null, true));
        assertEquals(1, channel.getUnreadMessageCount());
        channel.addUnreadMessage(null);
        assertEquals(2, channel.getUnreadMessageCount());
        NotificationManager.getInstance().clearAllNotifications(context, connection);
        assertNull(connection.getNotificationManager().getChannelManager(null, false));
        channel.addUnreadMessage(null);
        assertEquals(2, channel.getUnreadMessageCount());
    }

    @Test public void synchronousReadCallbackCannotRevivePersistentUnreadCounter() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        ServerConnectionManager connections = new ServerConnectionManager(context);
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.randomUUID();
        config.name = "read-callback-test";
        ServerConnectionInfo connection = new ServerConnectionInfo(connections, config, null, null,
                new ArrayList<>());
        ChannelNotificationManager channel = connection.getNotificationManager().getChannelManager("#room", true);
        NotificationManager.UnreadMessageCountCallback callback = (info, name, count, previous) -> {
            if (info == connection && count == 1) channel.clearUnreadMessages();
        };
        NotificationManager.getInstance().addGlobalUnreadMessageCountCallback(callback);
        java.util.concurrent.CountDownLatch result = new java.util.concurrent.CountDownLatch(1);
        int[] count = {-1};
        io.mrarm.irc.config.NotificationCountStorage.OnChannelCounterResult reader =
                (id, name, n, first) -> { count[0] = n; result.countDown(); };
        try {
            synchronized (channel) {
                channel.clearUnreadMessages();
                channel.addUnreadMessage(null);
                assertEquals(0, channel.getUnreadMessageCount());
            }
            io.mrarm.irc.config.NotificationCountStorage.getInstance(context)
                    .requestGetChannelCounter(config.uuid, "#room", new java.lang.ref.WeakReference<>(reader));
            assertTrue(result.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, count[0]);
        } finally {
            NotificationManager.getInstance().removeGlobalUnreadMessageCountCallback(callback);
        }
    }
}
