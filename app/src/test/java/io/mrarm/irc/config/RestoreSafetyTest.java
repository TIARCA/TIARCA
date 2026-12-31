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
        try (RestoreSafety.Session retry = RestoreSafety.beginRecovery(another)) {
            retry.complete();
        }
        assertFalse(RestoreSafety.isIncomplete(context));
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(context)) {
            assertNotNull(lease);
        }
    }

    @Test public void interruptedRestoreRecoversItsPreOperationSnapshot() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        android.content.SharedPreferences prefs=io.mrarm.irc.util.DefaultPreferences.get(context);
        String key=io.mrarm.irc.config.QuickCommandSettings.PREF_TMDB_KEY;
        prefs.edit().putString(key,"before-restore").commit();
        java.io.File snapshot=new java.io.File(context.getNoBackupFilesDir(),"test-recovery.zip");
        io.mrarm.irc.config.BackupManager.createBackup(context,snapshot,null);
        try(RestoreSafety.Session abandoned=RestoreSafety.begin(context,snapshot)) {
            prefs.edit().putString(key,"partially-applied").commit();
        }
        io.mrarm.irc.config.BackupManager.recoverInterrupted(context);
        assertEquals("before-restore",prefs.getString(key,null));
        assertFalse(RestoreSafety.isIncomplete(context));
        assertFalse(snapshot.exists());
    }

    @Test public void legacyWarningOnlyMarkerDoesNotBlockStartupOrANewRecoverableRestore() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        try(RestoreSafety.Session legacy=RestoreSafety.begin(context)) { }
        BackupManager.recoverInterrupted(context);
        assertTrue("Legacy marker continues to suspend maintenance",RestoreSafety.isIncomplete(context));
        java.io.File snapshot=new java.io.File(context.getNoBackupFilesDir(),"new-recovery.zip");
        BackupManager.createBackup(context,snapshot,null);
        try(RestoreSafety.Session current=RestoreSafety.begin(context,snapshot)) { current.complete(); }
        assertFalse(RestoreSafety.isIncomplete(context));
        assertFalse(snapshot.exists());
    }
}
