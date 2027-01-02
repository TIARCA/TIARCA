package io.mrarm.irc.identity;

import android.app.Application;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.Collections;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class PrivateHistoryInventorySafetyTest {
    @Test public void incompleteMigrationDoesNotReleasePrivateOrChannelProtections() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        UUID server = UUID.randomUUID();
        File fallback = new File(new File(context.getFilesDir(), "chat-logs"), server.toString());
        assertTrue(fallback.mkdirs());
        File history = new File(fallback, "messages-retained.db");
        assertTrue(history.createNewFile());
        String privateKey = PrivateHistoryManager.PROTECTED_PREFIX + server;
        String channelKey = PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX + server;
        android.content.SharedPreferences prefs = io.mrarm.irc.util.DefaultPreferences.get(context);
        prefs.edit().putStringSet(privateKey, Collections.singleton("owner"))
                .putStringSet(channelKey, Collections.singleton("#room")).commit();
        try {
            assertTrue(PrivateHistoryManager.historyInventoryIncomplete(context, server));
            PrivateHistoryManager.reconcileProtections(context, server, Collections.emptySet());
            PrivateHistoryManager.reconcileChannels(context, server, Collections.emptySet());
            assertEquals(Collections.singleton("owner"), PrivateHistoryManager.protectedOwners(context, server));
            assertEquals(Collections.singleton("#room"), PrivateHistoryManager.protectedChannels(context, server));
            assertTrue(history.delete());
            assertTrue(fallback.delete());
            if (context.getExternalFilesDir(null) != null) {
                assertFalse(PrivateHistoryManager.historyInventoryIncomplete(context, server));
                PrivateHistoryManager.reconcileProtections(context, server, Collections.emptySet());
                PrivateHistoryManager.reconcileChannels(context, server, Collections.emptySet());
                assertTrue(PrivateHistoryManager.protectedOwners(context, server).isEmpty());
                assertTrue(PrivateHistoryManager.protectedChannels(context, server).isEmpty());
            }
        } finally {
            history.delete();
            fallback.delete();
            prefs.edit().remove(privateKey).remove(channelKey).commit();
        }
    }
}
