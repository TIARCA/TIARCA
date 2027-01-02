package io.mrarm.irc;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.irc.identity.PrivateHistoryManager;
import io.mrarm.irc.util.DefaultPreferences;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33,application=IRCApplication.class)
public class ChatHistoryMaintenanceStartupTest {
    @Test public void enablingRetentionDoesNotCreateServerManagerByItself() {
        Context context=ApplicationProvider.getApplicationContext();
        ServerConnectionManager.destroyInstance();
        try {
            PrivateHistoryManager.setRetentionDays(context,false,30);
            ((IRCApplication)context).scheduleChatHistoryMaintenance();
            assertFalse(ServerConnectionManager.hasInstance());
        } finally {
            DefaultPreferences.get(context).edit().remove(PrivateHistoryManager.RETENTION).commit();
        }
    }
}
