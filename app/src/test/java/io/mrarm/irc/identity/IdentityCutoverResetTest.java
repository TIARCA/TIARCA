package io.mrarm.irc.identity;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityCutoverResetTest {
    @Test public void resetIsSelectiveAndRunsOnlyOnce() throws Exception {
        File root=Files.createTempDirectory("identity-cutover-reset").toFile();
        File marker=new File(root,"marker"),archive=new File(root,"irc-identities.db");
        File history=new File(root,"chat-logs"),account=new File(root,"accounts.db");
        history.mkdirs();write(new File(history,"day.sqlite"),"old history");
        write(new File(archive.getPath()+"-wal"),"old wal");write(account,"account/config fixture");
        int[] preferenceReset={0};
        assertTrue(IdentityCutoverReset.resetOnce(marker,archive,Collections.singletonList(history),()->preferenceReset[0]++));
        assertFalse(archive.exists());assertFalse(new File(archive.getPath()+"-wal").exists());assertFalse(history.exists());
        assertTrue(account.isFile());assertEquals(1,preferenceReset[0]);
        File newHistory=new File(root,"chat-logs");newHistory.mkdirs();File newer=new File(newHistory,"new.sqlite");write(newer,"new history");
        assertFalse(IdentityCutoverReset.resetOnce(marker,archive,Collections.singletonList(newHistory),()->preferenceReset[0]++));
        assertEquals("new history",new String(Files.readAllBytes(newer.toPath()),StandardCharsets.UTF_8));
        assertEquals(1,preferenceReset[0]);
    }

    @Test public void startedResetRecoversBeforeStoresCanOpen() throws Exception {
        File root=Files.createTempDirectory("identity-cutover-recovery").toFile();
        File marker=new File(root,"marker"),archive=new File(root,"irc-identities.db");
        File history=new File(root,"chat-logs");history.mkdirs();write(marker,"STARTED\n");
        write(archive,"old archive");write(new File(history,"private.sqlite"),"old PVT");
        assertTrue(IdentityCutoverReset.resetOnce(marker,archive,Collections.singletonList(history),null));
        assertEquals("DONE\n",new String(Files.readAllBytes(marker.toPath()),StandardCharsets.UTF_8));
        assertFalse(archive.exists());assertFalse(history.exists());
    }

    @Test public void resetDropsOnlyOldPrivateOwnerPreferences() throws Exception {
        Context context=ApplicationProvider.getApplicationContext();
        SharedPreferences preferences=io.mrarm.irc.util.DefaultPreferences.get(context);
        String oldOwner=PrivateHistoryManager.PROTECTED_PREFIX+java.util.UUID.randomUUID();
        String general="identity_archive_enabled",script="lua_automod_enabled";
        preferences.edit().putBoolean(oldOwner,true).putBoolean(general,true).putBoolean(script,true).commit();
        IdentityCutoverReset.clearProtectionPreferences(preferences);
        assertFalse(preferences.contains(oldOwner));
        assertTrue(preferences.getBoolean(general,false));assertTrue(preferences.getBoolean(script,false));
        preferences.edit().remove(general).remove(script).commit();
    }

    private static void write(File file,String value) throws Exception {
        File parent=file.getParentFile();if(parent!=null)parent.mkdirs();
        try(FileOutputStream output=new FileOutputStream(file)){output.write(value.getBytes(StandardCharsets.UTF_8));}
    }
}
