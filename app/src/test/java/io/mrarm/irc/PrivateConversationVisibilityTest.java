package io.mrarm.irc;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import io.mrarm.irc.config.ServerConfigData;

import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PrivateConversationVisibilityTest {

    @Test
    public void privateMessageConversationIsAddedToVisibleTabs() {
        Context context = ApplicationProvider.getApplicationContext();
        ServerConnectionManager manager = new ServerConnectionManager(context);
        ServerConfigData config = new ServerConfigData();
        config.uuid = java.util.UUID.randomUUID();
        ServerConnectionInfo connection = new ServerConnectionInfo(manager, config,
                null, null, null);
        try {
            connection.ensurePrivateConversationVisible("NewPeer");

            assertTrue(connection.hasOpenConversation("NewPeer"));
        } finally {
            connection.close();
        }
    }
}
