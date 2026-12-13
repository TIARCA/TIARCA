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
}
