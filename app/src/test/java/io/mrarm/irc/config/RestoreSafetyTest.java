package io.mrarm.irc.config;

import android.app.Application;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class RestoreSafetyTest {
    @Test public void abandonedSessionPersistsAcrossContextInstancesAndExplicitRetryClearsIt() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        assertFalse(RestoreSafety.isIncomplete(context));
        try (RestoreSafety.Session session = RestoreSafety.begin(context)) {
            assertTrue(RestoreSafety.isIncomplete(context));
            assertFalse(RestoreSafety.shouldWarn(context));
            assertNull(RestoreSafety.tryMaintenance(context));
        }
        Context another = new android.content.ContextWrapper(context);
        assertTrue(RestoreSafety.shouldWarn(another));
        assertNull(RestoreSafety.tryMaintenance(another));
        try (RestoreSafety.Session retry = RestoreSafety.begin(another)) {
            retry.complete();
        }
        assertFalse(RestoreSafety.isIncomplete(context));
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(context)) {
            assertNotNull(lease);
        }
    }
}
