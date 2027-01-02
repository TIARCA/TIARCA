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
import java.util.Date;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.dto.MessageInfo;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityCutoverResetTest {
    @Test public void networkCutoverClearsOnlyPrivateStreamsOnce() throws Exception {
        File parent=Files.createTempDirectory("identity-network-cutover").toFile();
        File marker=new File(parent,"marker"),archive=new File(parent,"irc-identities.db");
        File history=new File(parent,"chat-logs"),serverDir=new File(history,"server-uuid");
        File account=new File(parent,"accounts.db");serverDir.mkdirs();write(archive,"old archive");write(account,"account/config fixture");
        SQLiteMessageStorageApi storage=new SQLiteMessageStorageApi(serverDir);
        storage.setPrivateHistoryRouter((nick,message)->nick.startsWith("#")?null:
                ()->new io.mrarm.chatlib.android.storage.PrivateHistoryScope("session/"+nick));
        storage.addMessage("Alice",new MessageInfo(null,new Date(1000),"private",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("#room",new MessageInfo(null,new Date(2000),"public",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.dispose();
        int[] preferenceReset={0};
        assertTrue(IdentityCutoverReset.resetNetworkNamespaceOnce(marker,archive,
                Collections.singletonList(history),()->preferenceReset[0]++));
        assertFalse(archive.exists());assertTrue(account.isFile());assertEquals(1,preferenceReset[0]);
        storage=new SQLiteMessageStorageApi(serverDir);
        assertEquals(0,storage.getMessages("Alice",10,null,null,null,null).get().getMessages().size());
        assertEquals(1,storage.getMessages("#room",10,null,null,null,null).get().getMessages().size());
        storage.addMessage("Alice",new MessageInfo(null,new Date(3000),"after-cutover",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.dispose();
        assertFalse(IdentityCutoverReset.resetNetworkNamespaceOnce(marker,archive,
                Collections.singletonList(history),()->preferenceReset[0]++));
        storage=new SQLiteMessageStorageApi(serverDir);
        assertEquals(1,storage.getMessages("Alice",10,null,null,null,null).get().getMessages().size());
        storage.dispose();assertEquals(1,preferenceReset[0]);
    }

    @Test public void startedResetRecoversBeforeStoresCanOpen() throws Exception {
        File root=Files.createTempDirectory("identity-cutover-recovery").toFile();
        File marker=new File(root,"marker"),archive=new File(root,"irc-identities.db");
        File history=new File(root,"chat-logs"),serverDir=new File(history,"server-uuid");serverDir.mkdirs();
        SQLiteMessageStorageApi storage=new SQLiteMessageStorageApi(serverDir);
        storage.setPrivateHistoryRouter((nick,message)->nick.startsWith("#")?null:
                ()->new io.mrarm.chatlib.android.storage.PrivateHistoryScope("session/"+nick));
        storage.addMessage("Alice",new MessageInfo(null,new Date(1000),"private",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.addMessage("#room",new MessageInfo(null,new Date(2000),"public",MessageInfo.MessageType.NORMAL),null,null).get();
        storage.dispose();
        write(marker,"STARTED\n");write(archive,"old archive");
        assertTrue(IdentityCutoverReset.resetNetworkNamespaceOnce(marker,archive,Collections.singletonList(history),null));
        assertEquals("DONE\n",new String(Files.readAllBytes(marker.toPath()),StandardCharsets.UTF_8));
        assertFalse(archive.exists());assertTrue(history.isDirectory());
        storage=new SQLiteMessageStorageApi(serverDir);
        assertEquals(0,storage.getMessages("Alice",10,null,null,null,null).get().getMessages().size());
        assertEquals(1,storage.getMessages("#room",10,null,null,null,null).get().getMessages().size());
        storage.dispose();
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
