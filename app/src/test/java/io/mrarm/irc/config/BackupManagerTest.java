package io.mrarm.irc.config;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.exception.ZipException;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.setting.ListWithCustomSetting;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.irc.MonitoredUsersManager;
import io.mrarm.irc.util.theme.ThemeInfo;
import io.mrarm.irc.util.theme.UserPresetStore;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class BackupManagerTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        ServerConfigManager.getInstance(context).deleteAllServers(true);
        NotificationRuleManager.saveUserRuleSettings(context);
        UserPresetStore.replaceMarkedPresetIds(context, java.util.Collections.emptySet());
    }

    @Test
    public void historyRetentionPreferencesRoundTripPreservingLocalProtectionReferences() throws Exception {
        android.content.SharedPreferences prefs=DefaultPreferences.get(context);
        String privateDays=io.mrarm.irc.identity.PrivateHistoryManager.RETENTION;
        String channelDays=io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_RETENTION;
        String privateLimit=io.mrarm.irc.identity.PrivateHistoryManager.PRIVATE_LIMIT_MB;
        String channelLimit=io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_LIMIT_MB;
        String privateProtection=io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX+java.util.UUID.randomUUID();
        String channelProtection=io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX+java.util.UUID.randomUUID();
        io.mrarm.irc.identity.IdentityArchive identities=io.mrarm.irc.identity.IdentityArchive.get(context);
        io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,true);assertTrue(identities.clear());
        long now=System.currentTimeMillis();
        io.mrarm.irc.identity.IdentityRecognition.Sample sample=new io.mrarm.irc.identity.IdentityRecognition.Sample(
                "network:history-retention",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"protected","ident","host","acct",now);
        assertTrue(identities.recordRecognitionBatch(java.util.Collections.singletonList(
                new io.mrarm.irc.identity.IdentityRecognition.Event(sample)),identities.generation()));
        String owner=identities.archiveInstance()+"/identity/"+identities.findConsolidatedIdentity(sample,now);
        prefs.edit().remove(privateDays).remove(channelDays).remove(privateLimit).remove(channelLimit).commit();
        assertEquals(0,io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(context,false));
        assertEquals(0,io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(context,true));
        prefs.edit().putInt(privateDays,60).putInt(channelDays,90).putInt(privateLimit,64).putInt(channelLimit,128)
                .putStringSet(privateProtection,java.util.Collections.singleton(owner))
                .putStringSet(channelProtection,java.util.Collections.singleton("#channel")).commit();
        File backup=new File(temporaryFolder.getRoot(),"history-retention.zip");
        BackupManager.createBackup(context,backup,null);
        prefs.edit().putInt(privateDays,0).putInt(channelDays,0).putInt(privateLimit,0).putInt(channelLimit,0).commit();
        BackupManager.restoreBackup(context,backup,null);
        assertEquals(60,io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(context,false));
        assertEquals(90,io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(context,true));
        assertEquals(64,io.mrarm.irc.identity.PrivateHistoryManager.sizeLimitMb(context,false));
        assertEquals(128,io.mrarm.irc.identity.PrivateHistoryManager.sizeLimitMb(context,true));
        assertTrue(prefs.contains(privateProtection));assertTrue(prefs.contains(channelProtection));
        prefs.edit().remove(privateDays).remove(channelDays).remove(privateLimit).remove(channelLimit).commit();
        prefs.edit().remove(privateProtection).remove(channelProtection).commit();
        identities.clear();io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,false);
    }

    @Test
    public void generalBackupRestorePreservesTheLocalIdentityArchive() throws Exception {
        io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context, true);
        io.mrarm.irc.identity.IdentityArchiveSettings.setRetentionDays(context, 15);
        io.mrarm.irc.identity.IdentityArchiveSettings.setSizeLimitMb(context, 128);
        io.mrarm.irc.identity.IdentityArchiveSettings.setExpiryDays(context, 90);
        io.mrarm.irc.identity.IdentityArchive archive =
                io.mrarm.irc.identity.IdentityArchive.get(context);
        assertTrue(archive.clear());
        assertTrue(io.mrarm.irc.identity.IdentityArchiveSettings.isEnabled(context));
        long now = System.currentTimeMillis();
        io.mrarm.irc.identity.IdentityRecognition.Sample sample =
                new io.mrarm.irc.identity.IdentityRecognition.Sample("network-a",
                        io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Nick","ident",
                        "host.example","account",now);
        assertTrue(archive.recordRecognitionBatch(java.util.Collections.singletonList(
                new io.mrarm.irc.identity.IdentityRecognition.Event(sample)),
                io.mrarm.irc.identity.IdentityArchive.generation()));
        long id=archive.findConsolidatedIdentity(sample,now);
        assertTrue("Enabled archive must create a positive IEv2 identity ID",id>0);
        assertTrue(archive.hasConsolidatedIdentity(id));
        String instance=archive.archiveInstance();
        File backup = temporaryFolder.newFile("identity-settings.zip");
        backup.delete();
        BackupManager.createBackup(context, backup, null);
        io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context, false);
        io.mrarm.irc.identity.IdentityArchiveSettings.setRetentionDays(context, 7);
        io.mrarm.irc.identity.IdentityArchiveSettings.setSizeLimitMb(context, 0);
        io.mrarm.irc.identity.IdentityArchiveSettings.setExpiryDays(context, 0);
        ServerConfigData localOnly=createOrderedServer("local-only");
        String protectedKey=io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX+localOnly.uuid;
        String protectedOwner=archive.archiveInstance()+"/identity/"+id;
        DefaultPreferences.get(context).edit().putStringSet(protectedKey,
                java.util.Collections.singleton(protectedOwner)).commit();
        BackupManager.restoreBackup(context, backup, null);
        assertTrue(io.mrarm.irc.identity.IdentityArchiveSettings.isEnabled(context));
        assertEquals(15, io.mrarm.irc.identity.IdentityArchiveSettings.retentionDays(context));
        assertEquals(128, io.mrarm.irc.identity.IdentityArchiveSettings.sizeLimitMb(context));
        assertEquals(90, io.mrarm.irc.identity.IdentityArchiveSettings.expiryDays(context));
        assertTrue("General restore must not replace or clear IEv2",archive.hasConsolidatedIdentity(id));
        assertEquals("General restore must preserve IEv2 archive UUID",instance,archive.archiveInstance());
        assertNotNull("A local server absent from the source must remain installed",
                ServerConfigManager.getInstance(context).findServer(localOnly.uuid));
        assertEquals(java.util.Collections.singleton(protectedOwner),
                DefaultPreferences.get(context).getStringSet(protectedKey,java.util.Collections.emptySet()));
        DefaultPreferences.get(context).edit().remove(protectedKey).commit();
        ServerConfigManager.getInstance(context).deleteServer(localOnly,false);
        archive.clear();
        DefaultPreferences.get(context).edit()
                .remove(io.mrarm.irc.identity.IdentityArchiveSettings.ENABLED)
                .remove(io.mrarm.irc.identity.IdentityArchiveSettings.RETENTION)
                .remove(io.mrarm.irc.identity.IdentityArchiveSettings.SIZE_LIMIT_MB)
                .remove(io.mrarm.irc.identity.IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }

    @Test public void restoreWithoutIdentityCategoryPreservesExactIe2Archive() throws Exception {
        io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,true);
        io.mrarm.irc.identity.IdentityArchive archive=io.mrarm.irc.identity.IdentityArchive.get(context);
        assertTrue(archive.clear());
        long now=System.currentTimeMillis();
        io.mrarm.irc.identity.IdentityRecognition.Sample sample=new io.mrarm.irc.identity.IdentityRecognition.Sample(
                "network:backup-regression",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"resilienza","ident","host","acct",now);
        assertTrue(archive.recordRecognitionBatch(java.util.Collections.singletonList(
                new io.mrarm.irc.identity.IdentityRecognition.Event(sample)),archive.generation()));
        long identity=archive.findConsolidatedIdentity(sample,now);String uuid=archive.archiveInstance();
        File before=temporaryFolder.newFile("ie2-before.sqlite");before.delete();archive.snapshotTo(before);
        File backup=new File(temporaryFolder.getRoot(),"general-only.zip");
        BackupManager.createBackup(context,backup,null,java.util.Collections.singleton("general"));
        DefaultPreferences.get(context).edit().putString(QuickCommandSettings.PREF_TMDB_KEY,"after").commit();
        BackupManager.restoreBackup(context,backup,null,java.util.Collections.singleton("general"));
        File after=temporaryFolder.newFile("ie2-after.sqlite");after.delete();archive.snapshotTo(after);
        assertEquals(uuid,archive.archiveInstance());assertTrue(archive.hasConsolidatedIdentity(identity));
        assertArrayEquals(Files.readAllBytes(before.toPath()),Files.readAllBytes(after.toPath()));
        archive.clear();io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,false);
    }

    @Test public void cleanInstallRestoreKeepsPvtContinuityAcrossNicknamesAndRepeatedImport() throws Exception {
        io.mrarm.irc.identity.IdentityArchive archive=io.mrarm.irc.identity.IdentityArchive.get(context);
        io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,true);
        assertTrue(archive.clear());
        ServerConfigData server=createOrderedServer("PVT restore");
        String network="network:"+server.uuid;
        long now=System.currentTimeMillis();
        io.mrarm.irc.identity.IdentityRecognition.Sample first=new io.mrarm.irc.identity.IdentityRecognition.Sample(
                network,io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"PeerOld","oldIdent","old.host","verified-account",now);
        io.mrarm.irc.identity.IdentityRecognition.Sample second=new io.mrarm.irc.identity.IdentityRecognition.Sample(
                network,io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"PeerNew","newIdent","new.host","verified-account",now+1);
        assertTrue(archive.recordRecognitionBatch(java.util.Arrays.asList(
                new io.mrarm.irc.identity.IdentityRecognition.Event(first),
                new io.mrarm.irc.identity.IdentityRecognition.Event(second)),archive.generation()));
        long identity=archive.findConsolidatedIdentity(first,now+2);
        assertTrue(identity>0);
        assertEquals(identity,archive.findConsolidatedIdentity(second,now+2));
        // Model a populated IEv2 export, not just the two identities that own
        // the PVT rows exercised below.
        io.mrarm.irc.identity.IdentityRecognition.Sample populationLast=null;
        for(int start=0;start<1024;start+=128) {
            java.util.List<io.mrarm.irc.identity.IdentityRecognition.Event> events=new java.util.ArrayList<>();
            for(int i=start;i<Math.min(start+128,1024);i++) {
                populationLast=new io.mrarm.irc.identity.IdentityRecognition.Sample(network,
                        io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"FixtureNick"+i,"ident"+i,
                        "fixture"+i+".example","fixture-account-"+i,now+100+i);
                events.add(new io.mrarm.irc.identity.IdentityRecognition.Event(populationLast));
            }
            assertTrue(archive.recordRecognitionBatch(events,archive.generation()));
        }
        assertTrue(populationLast!=null&&archive.findConsolidatedIdentity(populationLast,now+2000)>0);
        String archiveUuid=archive.archiveInstance();

        java.io.File logDir=ServerConfigManager.getInstance(context).getServerChatLogDir(server.uuid);
        Files.createDirectories(logDir.toPath());
        io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(logDir);
        io.mrarm.chatlib.irc.ServerConnectionData liveData=new io.mrarm.chatlib.irc.ServerConnectionData();
        notePeer(liveData,"PeerOld","oldIdent","old.host","verified-account");
        notePeer(liveData,"PeerNew","newIdent","new.host","verified-account");
        io.mrarm.irc.identity.PrivateHistoryRouter liveRouter=new io.mrarm.irc.identity.PrivateHistoryRouter(
                context,liveData,()->network,server.uuid.toString());
        String orphanOwner="00000000-0000-0000-0000-000000000001/identity/198";
        storage.setPrivateHistoryRouter((nick,message)->nick.equals("OrphanPeer")
                ?()->new io.mrarm.chatlib.android.storage.PrivateHistoryScope(orphanOwner)
                :liveRouter.capture(nick,message));
        try {
            storage.addMessage("PeerOld",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(now),
                    "first-private-message",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            storage.addMessage("PeerNew",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(now+1),
                    "second-private-message",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            storage.addMessage("PeerOld",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(now+2),
                    "redacted-by-user",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            storage.addMessage("OrphanPeer",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(now+2),
                    "preserved-orphan-message",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            io.mrarm.chatlib.dto.MessageList beforeDelete=storage.getMessages("PeerOld",20,
                    new io.mrarm.chatlib.dto.MessageFilterOptions(),null,null,null).get();
            io.mrarm.chatlib.dto.MessageId redactedId=null;
            for(int i=0;i<beforeDelete.getMessages().size();i++)
                if("redacted-by-user".equals(beforeDelete.getMessages().get(i).getMessage()))
                    redactedId=beforeDelete.getMessageIds().get(i);
            assertNotNull(redactedId);
            storage.deleteMessages("PeerOld",java.util.Collections.singletonList(redactedId),null,null).get();
            String owner=storage.getPrivateHistoryScope("PeerOld").get().owner;
            assertEquals(owner,storage.getPrivateHistoryScope("PeerNew").get().owner);
            assertTrue(owner.startsWith(archiveUuid+"/identity/"));

            java.util.Set<String> selected=new java.util.HashSet<>(java.util.Arrays.asList("servers","identity","pvt"));
            java.io.File combined=new java.io.File(temporaryFolder.getRoot(),"pvt-continuity.zip");
            BackupManager.createBackup(context,combined,null,selected);
            java.io.File encrypted=new java.io.File(temporaryFolder.getRoot(),"pvt-continuity-encrypted.zip");
            BackupManager.createBackup(context,encrypted,"synthetic-password",selected);

            // Existing-install restore must not duplicate valid or orphan rows.
            BackupManager.restoreBackup(context,combined,null,selected);
            assertPvtMessages(storage,"PeerOld");assertPvtMessages(storage,"PeerNew");
            assertOrphanHistory(logDir,orphanOwner);

            // A valid local owner must not be stranded by replacing its archive
            // with another UUID. An owner that is already orphaned stays opaque.
            java.io.File foreignArchive=new java.io.File(temporaryFolder.getRoot(),"different-identity.sqlite");
            archive.snapshotTo(foreignArchive);
            try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                    foreignArchive.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                android.content.ContentValues values=new android.content.ContentValues();
                values.put("instance","00000000-0000-0000-0000-000000000002");
                assertEquals(1,db.update("ie2_metadata",values,"id=1",null));
            }
            try {
                archive.validateReplacement(foreignArchive,java.util.Collections.singleton(owner),
                        java.util.Collections.singleton(owner));
                fail("Replacing a locally valid PVT identity with another UUID must be rejected");
            } catch(io.mrarm.irc.identity.IdentityArchiveImport.PrivateHistoryConflict expected) {
                assertTrue(expected.getMessage().contains("locally valid private history owner"));
                assertEquals("RESTORE_WOULD_ORPHAN_LOCAL_HISTORY",expected.reasonCode());
            }
            archive.validateReplacement(foreignArchive,java.util.Collections.emptySet(),
                    java.util.Collections.singleton(orphanOwner));

            // A clean installation has no server stream or populated local Identity Engine.
            storage.close();
            ServerConfigManager.getInstance(context).deleteAllServers(true);
            assertTrue(archive.clear());
            BackupManager.restoreBackup(context,combined,null,selected);
            assertEquals(archiveUuid,archive.archiveInstance());
            assertTrue(archive.hasConsolidatedIdentity(identity));
            assertEquals(identity,archive.findConsolidatedIdentity(first,now+2));
            assertEquals(identity,archive.findConsolidatedIdentity(second,now+2));
            assertEquals(server.uuid,ServerConfigManager.getInstance(context).getServers().get(0).uuid);

            java.io.File restoredDir=ServerConfigManager.getInstance(context).getServerChatLogDir(server.uuid);
            Files.createDirectories(restoredDir.toPath());
            io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi restored=
                    new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(restoredDir);
            io.mrarm.chatlib.irc.ServerConnectionData restoredData=new io.mrarm.chatlib.irc.ServerConnectionData();
            notePeer(restoredData,"PeerOld","oldIdent","old.host","verified-account");
            notePeer(restoredData,"PeerNew","newIdent","new.host","verified-account");
            io.mrarm.irc.identity.PrivateHistoryRouter restoredRouter=new io.mrarm.irc.identity.PrivateHistoryRouter(
                    context,restoredData,()->network,server.uuid.toString());
            restored.setPrivateHistoryRouter(restoredRouter::capture);
            try {
                assertEquals(owner,restored.getPrivateHistoryScope("PeerOld").get().owner);
                assertEquals(owner,restored.getPrivateHistoryScope("PeerNew").get().owner);
                assertPvtMessages(restored,"PeerOld");assertPvtMessages(restored,"PeerNew");
                assertEquals(0,restored.getMessages("OrphanPeer",20,
                        new io.mrarm.chatlib.dto.MessageFilterOptions(),null,null,null).get().getMessages().size());
                assertOrphanHistory(restoredDir,orphanOwner);

                // Re-import must retain the exact two records via history_imports deduplication.
                BackupManager.restoreBackup(context,combined,null,selected);
                assertPvtMessages(restored,"PeerOld");assertPvtMessages(restored,"PeerNew");
                assertOrphanHistory(restoredDir,orphanOwner);
                assertEquals(owner,restored.getPrivateHistoryScope("PeerOld").get().owner);
                assertEquals(owner,restored.getPrivateHistoryScope("PeerNew").get().owner);

                java.io.File settingsOnly=new java.io.File(temporaryFolder.getRoot(),"general-only-after-pvt.zip");
                BackupManager.createBackup(context,settingsOnly,null,java.util.Collections.singleton("general"));
                java.io.File identityBefore=new java.io.File(temporaryFolder.getRoot(),"identity-before-general.sqlite");
                archive.snapshotTo(identityBefore);
                String tmdb=DefaultPreferences.get(context).getString(QuickCommandSettings.PREF_TMDB_KEY,null);
                BackupManager.restoreBackup(context,settingsOnly,null,java.util.Collections.singleton("general"));
                java.io.File identityAfter=new java.io.File(temporaryFolder.getRoot(),"identity-after-general.sqlite");
                archive.snapshotTo(identityAfter);
                assertArrayEquals(Files.readAllBytes(identityBefore.toPath()),Files.readAllBytes(identityAfter.toPath()));
                assertEquals(tmdb,DefaultPreferences.get(context).getString(QuickCommandSettings.PREF_TMDB_KEY,null));
                assertEquals(owner,restored.getPrivateHistoryScope("PeerOld").get().owner);
                assertEquals(owner,restored.getPrivateHistoryScope("PeerNew").get().owner);
                assertPvtMessages(restored,"PeerOld");assertPvtMessages(restored,"PeerNew");
            } finally { restored.close(); }

            // Exercise the encrypted path against a second clean installation.
            ServerConfigManager.getInstance(context).deleteAllServers(true);
            assertTrue(archive.clear());
            BackupManager.restoreBackup(context,encrypted,"synthetic-password",selected);
            assertEquals(archiveUuid,archive.archiveInstance());
            assertTrue(archive.hasConsolidatedIdentity(identity));
            java.io.File encryptedRestoredDir=ServerConfigManager.getInstance(context).getServerChatLogDir(server.uuid);
            io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi encryptedRestored=
                    new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(encryptedRestoredDir);
            io.mrarm.chatlib.irc.ServerConnectionData encryptedData=new io.mrarm.chatlib.irc.ServerConnectionData();
            notePeer(encryptedData,"PeerOld","oldIdent","old.host","verified-account");
            notePeer(encryptedData,"PeerNew","newIdent","new.host","verified-account");
            encryptedRestored.setPrivateHistoryRouter(new io.mrarm.irc.identity.PrivateHistoryRouter(
                    context,encryptedData,()->network,server.uuid.toString())::capture);
            try {
                assertPvtMessages(encryptedRestored,"PeerOld");assertPvtMessages(encryptedRestored,"PeerNew");
                assertOrphanHistory(encryptedRestoredDir,orphanOwner);
                BackupManager.restoreBackup(context,encrypted,"synthetic-password",selected);
                assertPvtMessages(encryptedRestored,"PeerOld");assertOrphanHistory(encryptedRestoredDir,orphanOwner);
            } finally {encryptedRestored.close();}
        } finally {
            try {storage.close();} catch(RuntimeException ignored) { }
            ServerConfigManager.getInstance(context).deleteAllServers(true);
            archive.clear();io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,false);
        }
    }

    private static void notePeer(io.mrarm.chatlib.irc.ServerConnectionData data,String nick,
            String ident,String host,String account) {
        data.getIdentityCache().memberJoined("#room",nick);
        data.getIdentityCache().note(nick,ident,host,account);
    }

    private static void assertPvtMessages(io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage,
            String nick) throws Exception {
        java.util.List<io.mrarm.chatlib.dto.MessageInfo> messages=storage.getMessages(
                nick,20,new io.mrarm.chatlib.dto.MessageFilterOptions(),null,null,null).get().getMessages();
        assertEquals(2,messages.size());
        java.util.Set<String> bodies=new java.util.HashSet<>();
        for(io.mrarm.chatlib.dto.MessageInfo message:messages)bodies.add(message.getMessage());
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(
                "first-private-message","second-private-message")),bodies);
    }

    private static void assertOrphanHistory(java.io.File directory,String owner) throws Exception {
        java.io.File database=new java.io.File(directory,"messages-history.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                database.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT count(*),min(private_owner) FROM tiarca_history"
                    +" WHERE stream='p' AND type<>-1 AND private_owner=? AND text='preserved-orphan-message'",
                    new String[]{owner})) {
            assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));assertEquals(owner,c.getString(1));
        }
    }

    @Test public void stricterRestoredRetentionIsDetectedBeforeAnyRestore() throws Exception {
        String retention=io.mrarm.irc.identity.PrivateHistoryManager.RETENTION;
        DefaultPreferences.get(context).edit().putInt(retention,30).commit();
        File backup=new File(temporaryFolder.getRoot(),"stricter-retention.zip");
        java.util.Set<String> categories=new java.util.HashSet<>(java.util.Arrays.asList("servers","identity","pvt"));
        BackupManager.createBackup(context,backup,null,categories);
        DefaultPreferences.get(context).edit().putInt(retention,90).commit();
        java.util.List<String> changes=BackupManager.restrictiveRetentionChanges(context,backup,null,categories);
        assertTrue(changes.toString(),changes.contains("PVT: retention (90 → 30)"));
        assertEquals(90,io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(context));
        DefaultPreferences.get(context).edit().remove(retention).commit();
    }

    @Test
    public void roundTripBackupAndRestorePreservesMonitorListAndNetworkAssociations() throws Exception {
        ServerConfigManager configManager = ServerConfigManager.getInstance(context);

        // Network A
        ServerConfigData serverA = new ServerConfigData();
        serverA.name = "SimosNap";
        serverA.uuid = UUID.randomUUID();
        serverA.network = "SimosNap";
        serverA.address = "irc.simosnap.org";
        serverA.port = 6697;

        MonitoredUsersManager managerA = new MonitoredUsersManager(serverA, () -> configManager.saveServerConfiguration(serverA));
        managerA.addMonitoredUser("Pippo", true, false);
        ServerConfigData.MonitoredUser userA2 = managerA.addMonitoredUser("Pluto", true, true);
        managerA.addAlias(null, userA2, "PlutoAway");
        ServerConfigData.MonitoredUser userA3 = managerA.addMonitoredUser("Paperino", false, false);
        userA3.lastKnownState = ServerConfigData.MonitoredUser.STATE_OFFLINE;
        userA3.lastSeen = 1700000000000L;
        userA3.lastStateTimestamp = 1700000000000L;
        ServerConfigData.MonitoredUser userA4 = managerA.addMonitoredUser("Gastone", false, false);
        userA4.lastKnownState = ServerConfigData.MonitoredUser.STATE_OFFLINE;
        userA4.lastSeen = null;
        userA4.lastStateTimestamp = 0;
        configManager.saveServer(serverA);

        // Network B
        ServerConfigData serverB = new ServerConfigData();
        serverB.name = "Libera";
        serverB.uuid = UUID.randomUUID();
        serverB.network = "Libera.Chat";
        serverB.address = "irc.libera.chat";
        serverB.port = 6697;

        MonitoredUsersManager managerB = new MonitoredUsersManager(serverB, () -> configManager.saveServerConfiguration(serverB));
        managerB.addMonitoredUser("Mario", false, true);
        configManager.saveServer(serverB);

        File backupFile = new File(temporaryFolder.getRoot(), "backup.zip");

        // Create Backup
        BackupManager.createBackup(context, backupFile, null);
        assertTrue(BackupManager.verifyBackupFile(backupFile));

        // Clean Install Simulation: delete all servers and disconnect
        ServerConnectionManager.getInstance(context).disconnectAndRemoveAllConnections(true);
        configManager.deleteAllServers(true);
        assertTrue(configManager.getServers().isEmpty());

        // Restore Backup
        BackupManager.restoreBackup(context, backupFile, null);

        List<ServerConfigData> restoredServers = configManager.getServers();
        assertEquals(2, restoredServers.size());

        ServerConfigData restoredA = configManager.findServer(serverA.uuid);
        assertNotNull(restoredA);
        assertEquals("SimosNap", restoredA.name);
        assertEquals("SimosNap", restoredA.network);
        MonitoredUsersManager restoredManagerA = new MonitoredUsersManager(restoredA);
        assertEquals(4, restoredManagerA.getMonitoredUsers().size());

        ServerConfigData.MonitoredUser restoredA1 = restoredManagerA.getMonitoredUser(null, "Pippo");
        assertNotNull(restoredA1);
        assertTrue(restoredA1.notifyOnline);
        assertTrue(!restoredA1.notifyOffline);

        ServerConfigData.MonitoredUser restoredA2 = restoredManagerA.getMonitoredUser(null, "Pluto");
        assertNotNull(restoredA2);
        assertTrue(restoredA2.notifyOnline);
        assertTrue(restoredA2.notifyOffline);
        List<ServerConfigData.MonitoredAlias> aliasesA2 = restoredManagerA.getAliases(restoredA2);
        assertEquals(2, aliasesA2.size());
        assertEquals("Pluto", aliasesA2.get(0).nick);
        assertEquals("PlutoAway", aliasesA2.get(1).nick);

        ServerConfigData.MonitoredUser restoredA3 = restoredManagerA.getMonitoredUser(null, "Paperino");
        assertNotNull(restoredA3);
        assertEquals(ServerConfigData.MonitoredUser.STATE_OFFLINE, restoredA3.lastKnownState);
        assertEquals(Long.valueOf(1700000000000L), restoredA3.lastSeen);
        assertNull(restoredA3.onlineSince);

        ServerConfigData.MonitoredUser restoredA4 = restoredManagerA.getMonitoredUser(null, "Gastone");
        assertNotNull(restoredA4);
        assertEquals(ServerConfigData.MonitoredUser.STATE_OFFLINE, restoredA4.lastKnownState);
        assertNull(restoredA4.lastSeen);
        assertNull(restoredA4.onlineSince);

        ServerConfigData restoredB = configManager.findServer(serverB.uuid);
        assertNotNull(restoredB);
        assertEquals("Libera", restoredB.name);
        assertEquals("Libera.Chat", restoredB.network);
        MonitoredUsersManager restoredManagerB = new MonitoredUsersManager(restoredB);
        assertEquals(1, restoredManagerB.getMonitoredUsers().size());

        ServerConfigData.MonitoredUser restoredB1 = restoredManagerB.getMonitoredUser(null, "Mario");
        assertNotNull(restoredB1);
        assertTrue(!restoredB1.notifyOnline);
        assertTrue(restoredB1.notifyOffline);
    }

    @Test
    public void roundTripBackupAndRestorePreservesStatusMessageRoutingPreference() throws Exception {
        DefaultPreferences.get(context).edit()
                .putBoolean(ChatSettings.PREF_SEPARATE_STATUS_MESSAGES, true)
                .commit();

        File backupFile = new File(temporaryFolder.getRoot(), "statusmsg_backup.zip");
        BackupManager.createBackup(context, backupFile, null);

        DefaultPreferences.get(context).edit()
                .putBoolean(ChatSettings.PREF_SEPARATE_STATUS_MESSAGES, false)
                .commit();
        BackupManager.restoreBackup(context, backupFile, null);

        assertTrue(DefaultPreferences.get(context).getBoolean(
                ChatSettings.PREF_SEPARATE_STATUS_MESSAGES, false));
    }

    @Test
    public void roundTripBackupAndRestorePreservesStatusMessageDisplayMode() throws Exception {
        DefaultPreferences.get(context).edit()
                .putString(ChatSettings.PREF_STATUS_MESSAGE_MODE,
                        StatusMessageDisplaySettings.MODE_PREFIX)
                .commit();
        File backupFile = new File(temporaryFolder.getRoot(), "statusmsg_mode_backup.zip");
        BackupManager.createBackup(context, backupFile, null);

        DefaultPreferences.get(context).edit()
                .putString(ChatSettings.PREF_STATUS_MESSAGE_MODE,
                        StatusMessageDisplaySettings.MODE_PLAIN)
                .commit();
        BackupManager.restoreBackup(context, backupFile, null);

        assertEquals(StatusMessageDisplaySettings.MODE_PREFIX,
                StatusMessageDisplaySettings.getMode(DefaultPreferences.get(context)));
    }

    @Test
    public void replyGesturePreferencesKeepDefaultsAndSurviveBackup() throws Exception {
        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        String[] keys = {
                ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION,
                ChatSettings.PREF_NICK_SWIPE_LEFT_CHANNEL_ACTION,
                ChatSettings.PREF_NICK_SWIPE_RIGHT_PRIVATE_ACTION,
                ChatSettings.PREF_NICK_SWIPE_LEFT_PRIVATE_ACTION,
                ChatSettings.PREF_BODY_SWIPE_RIGHT_CHANNEL_ACTION,
                ChatSettings.PREF_BODY_SWIPE_LEFT_CHANNEL_ACTION,
                ChatSettings.PREF_BODY_SWIPE_RIGHT_PRIVATE_ACTION,
                ChatSettings.PREF_BODY_SWIPE_LEFT_PRIVATE_ACTION
        };
        String[] defaults = {"reply", "private", "reply", "whois", "none", "none", "none", "none"};
        String[] custom = {"copy", "mention", "none", "monitor", "reply", "private", "whois", "reply"};
        try {
            for (int i = 0; i < keys.length; i++) {
                prefs.edit().remove(keys[i]).commit();
                assertEquals(defaults[i], ChatSettings.getDefaultValue(keys[i]));
                prefs.edit().putString(keys[i], custom[i]).commit();
            }
            File archive = new File(temporaryFolder.getRoot(), "reply-gestures.zip");
            BackupManager.createBackup(context, archive, null);
            for (String key : keys) prefs.edit().remove(key).commit();
            BackupManager.restoreBackup(context, archive, null);
            for (int i = 0; i < keys.length; i++)
                assertEquals(custom[i], prefs.getString(keys[i], null));
        } finally {
            for (String key : keys) prefs.edit().remove(key).commit();
        }
    }

    @Test
    public void moderationPresetsSurviveBackupAndRestore() throws Exception {
        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        String key = "operator_sequence_presets_v1";
        String value = "[{\"name\":\"Test\",\"actions\":[[\"BAN\",\"HOST\",78,97,false,\"6h\",\"\",\"\"]]}]";
        try {
            prefs.edit().remove(key).commit();
            assertEquals("[]", prefs.getString(key, "[]"));
            prefs.edit().putString(key, value).commit();
            File archive = new File(temporaryFolder.getRoot(), "moderation-presets.zip");
            BackupManager.createBackup(context, archive, null);
            prefs.edit().remove(key).commit();
            BackupManager.restoreBackup(context, archive, null);
        assertEquals(value, prefs.getString(key, null));
        } finally {
            prefs.edit().remove(key).commit();
        }
    }

    @Test
    public void roundTripBackupAndRestorePreservesGamePreferences() throws Exception {
        DefaultPreferences.get(context).edit()
                .putBoolean(QuickCommandSettings.PREF_DICE_ENABLED, false)
                .putBoolean(QuickCommandSettings.PREF_COIN_ENABLED, false).commit();
        File backupFile = new File(temporaryFolder.getRoot(), "game_preferences.zip");
        BackupManager.createBackup(context, backupFile, null);
        DefaultPreferences.get(context).edit()
                .remove(QuickCommandSettings.PREF_DICE_ENABLED)
                .remove(QuickCommandSettings.PREF_COIN_ENABLED).commit();
        BackupManager.restoreBackup(context, backupFile, null);
        assertTrue(!DefaultPreferences.get(context).getBoolean(
                QuickCommandSettings.PREF_DICE_ENABLED, true));
        assertTrue(!DefaultPreferences.get(context).getBoolean(
                QuickCommandSettings.PREF_COIN_ENABLED, true));
    }

    @Test
    public void roundTripBackupAndRestorePreservesPersonalTmdbKey() throws Exception {
        DefaultPreferences.get(context).edit()
                .putString(QuickCommandSettings.PREF_TMDB_KEY, "personal-backup-test-key").commit();
        File backupFile = new File(temporaryFolder.getRoot(), "tmdb_backup.zip");
        BackupManager.createBackup(context, backupFile, null);
        DefaultPreferences.get(context).edit().remove(QuickCommandSettings.PREF_TMDB_KEY).commit();
        BackupManager.restoreBackup(context, backupFile, null);
        assertEquals("personal-backup-test-key", QuickCommandSettings.getTmdbKey(context));
    }

    @Test
    public void roundTripBackupAndRestorePreservesImportedPresetRegistry() throws Exception {
        ThemeInfo importedPreset = new ThemeInfo();
        importedPreset.uuid = UUID.randomUUID();
        UserPresetStore.mark(context, importedPreset);

        File backupFile = new File(temporaryFolder.getRoot(), "preset_backup.zip");
        BackupManager.createBackup(context, backupFile, null);

        UserPresetStore.unmark(context, importedPreset);
        assertTrue(!UserPresetStore.contains(context, importedPreset));

        BackupManager.restoreBackup(context, backupFile, null);

        assertTrue(UserPresetStore.contains(context, importedPreset));
    }

    @Test
    public void restoresEncryptedBackupCreatedByLegacyZip4j13() throws Exception {
        // Real AES-256 archive generated with Zip4j 1.3.3 (see Phase A migration).
        // Fixture has preferences.json, notification_rules.json, command_aliases.json.
        // The base64 is kept in source so tests do not download the old dependency.
        String encodedLegacyArchive = "UEsDBBQACQBjAIs6Z10AAAAAAAAAAAAAAAAQAAsAcHJlZmVyZW5jZXMuanNvbgGZBwACAEFFAwgAkD7IOHBvjfo15DL4C8CGiagPfEaqDuMYBfjrYF/jGKnKcwAh51p6jvkxPB6LmgWbr89qRMjPfaNzgoN7UVoYqeN/UEsHCAAAAABCAAAAJAAAAFBLAwQUAAkAYwCLOmddAAAAAAAAAAAAAAAAFwALAG5vdGlmaWNhdGlvbl9ydWxlcy5qc29uAZkHAAIAQUUDCACVL5ccESh1ZuLUQ7wOdxR7V4qUMtOyGjJwaVt4UVf7kTf9KdfEEifH4xxFX4lFu5wsslqgyg9mUXmCPHsvNlEAtBGu8z3AiEW8rk7q1o9ARQin1jCy5Y7mDd8JVG9qE2JqHvBT122kU5CPP4Cnvh+qT09GAVuqNHqdjhdNOhYxWmg0WDZZJEXYUEsHCAAAAACIAAAAswAAAFBLAwQUAAkAYwCLOmddAAAAAAAAAAAAAAAAFAALAGNvbW1hbmRfYWxpYXNlcy5qc29uAZkHAAIAQUUDCABYD5MoJN3HHxj2vo+mI32X7yfgR1/NR/n7CDxH1S8S6FBLBwgAAAAAIAAAAAIAAABQSwECFAAUAAkAYwCLOmddAAAAAEIAAAAkAAAAEAALAAAAAAAAAAAAAAAAAAAAcHJlZmVyZW5jZXMuanNvbgGZBwACAEFFAwgAUEsBAhQAFAAJAGMAizpnXQAAAACIAAAAswAAABcACwAAAAAAAAAAAAAAiwAAAG5vdGlmaWNhdGlvbl9ydWxlcy5qc29uAZkHAAIAQUUDCABQSwECFAAUAAkAYwCLOmddAAAAACAAAAACAAAAFAALAAAAAAAAAAAAAABjAQAAY29tbWFuZF9hbGlhc2VzLmpzb24BmQcAAgBBRQMIAFBLBQYAAAAAAwADAOYAAADQAQAAAAA=";
        File archive = new File(temporaryFolder.getRoot(), "zip4j-1x-encrypted.zip");
        Files.write(archive.toPath(), Base64.getDecoder().decode(encodedLegacyArchive));

        assertTrue(BackupManager.verifyBackupFile(archive));
        assertTrue(BackupManager.isBackupPasswordProtected(archive));
        try (ZipFile legacy = new ZipFile(archive, "legacy-password".toCharArray())) {
            assertEquals(AesKeyStrength.KEY_STRENGTH_256, legacy.getFileHeader("preferences.json")
                    .getAesExtraDataRecord().getAesKeyStrength());
        }
        DefaultPreferences.get(context).edit()
                .putString("phase_a_legacy_marker", "newer-install-value").commit();

        BackupManager.restoreBackup(context, archive, "legacy-password");

        assertEquals("newer-install-value", DefaultPreferences.get(context)
                .getString("phase_a_legacy_marker", null));
    }

    @Test
    public void encryptedBackupRoundTripAndWrongPasswordPreserveExistingPreferences() throws Exception {
        final String key = QuickCommandSettings.PREF_TMDB_KEY;
        File archive = new File(temporaryFolder.getRoot(), "encrypted-backup.zip");
        DefaultPreferences.get(context).edit().putString(key, "saved-value").commit();

        BackupManager.createBackup(context, archive, "correct-password");
        assertTrue(BackupManager.verifyBackupFile(archive));
        assertTrue(BackupManager.isBackupPasswordProtected(archive));
        try (ZipFile zip = new ZipFile(archive, "correct-password".toCharArray())) {
            assertNotNull(zip.getFileHeader("preferences.json"));
            assertEquals(EncryptionMethod.AES,
                    zip.getFileHeader("preferences.json").getEncryptionMethod());
            assertEquals(AesKeyStrength.KEY_STRENGTH_256,
                    zip.getFileHeader("preferences.json").getAesExtraDataRecord()
                            .getAesKeyStrength());
            assertNotNull(zip.getFileHeader("notification_rules.json"));
            assertNotNull(zip.getFileHeader("command_aliases.json"));
        }

        DefaultPreferences.get(context).edit().putString(key, "current-value").commit();
        try {
            BackupManager.restoreBackup(context, archive, "wrong-password");
            fail("Wrong password must reject a protected backup");
        } catch (IOException expected) {
            Throwable cause = expected;
            boolean wrongPassword = false;
            while (cause != null) {
                if (cause instanceof ZipException
                        && ((ZipException) cause).getType() == ZipException.Type.WRONG_PASSWORD) {
                    wrongPassword = true;
                    break;
                }
                cause = cause.getCause();
            }
            assertTrue("Wrong password must be distinguishable", wrongPassword);
        }
        assertEquals("current-value", DefaultPreferences.get(context).getString(key, null));

        BackupManager.restoreBackup(context, archive, "correct-password");
        assertEquals("saved-value", DefaultPreferences.get(context).getString(key, null));
    }

    @Test
    public void encryptedBackupPreservesCustomFontFileAndArchivePath() throws Exception {
        // A fresh Robolectric application must not reuse SettingsHelper's singleton
        // from a prior test; otherwise it reads another test's SharedPreferences.
        org.robolectric.util.ReflectionHelpers.setStaticField(SettingsHelper.class, "mInstance", null);
        String fontName = "sample-font.ttf";
        byte[] originalFont = "test-font-data".getBytes(StandardCharsets.UTF_8);
        File storedFont = ListWithCustomSetting.getCustomFile(
                context, ChatSettings.PREF_FONT, fontName);
        assertNotNull(storedFont);
        storedFont.getParentFile().mkdirs();
        Files.write(storedFont.toPath(), originalFont);
        DefaultPreferences.get(context).edit()
                .putString(ChatSettings.PREF_FONT, "custom:" + fontName).commit();
        assertTrue("Custom font must be included by SettingsHelper",
                SettingsHelper.getInstance(context).getCustomFiles().contains(storedFont));

        File archive = new File(temporaryFolder.getRoot(), "font-encrypted.zip");
        BackupManager.createBackup(context, archive, "font-password");
        try (ZipFile zip = new ZipFile(archive, "font-password".toCharArray())) {
            List<String> entryNames = new ArrayList<>();
            for (FileHeader entry : zip.getFileHeaders())
                entryNames.add(entry.getFileName());
            assertNotNull("Backup ZIP entries: " + entryNames,
                    zip.getFileHeader("pref_values/" + storedFont.getName()));
        }

        assertTrue(storedFont.delete());
        BackupManager.restoreBackup(context, archive, "font-password");
        assertArrayEquals(originalFont, Files.readAllBytes(storedFont.toPath()));
    }

    @Test
    public void plainBackupIsDetectedAsUnencrypted() throws Exception {
        File archive = new File(temporaryFolder.getRoot(), "plain-backup.zip");
        BackupManager.createBackup(context, archive, null);
        assertTrue(BackupManager.verifyBackupFile(archive));
        assertFalse(BackupManager.isBackupPasswordProtected(archive));
        try (ZipFile zip = new ZipFile(archive)) {
            assertNotNull(zip.getFileHeader("preferences.json"));
            assertNotNull(zip.getFileHeader("notification_rules.json"));
            assertNotNull(zip.getFileHeader("command_aliases.json"));
        }
    }

    @Test
    public void restoresOldBackupWithoutMonitorListGracefully() throws Exception {
        File zipFile = new File(temporaryFolder.getRoot(), "old_backup.zip");
        StringWriter rulesWriter = new StringWriter();
        NotificationRuleManager.saveUserRuleSettings(context, rulesWriter);

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            zos.putNextEntry(new ZipEntry("preferences.json"));
            zos.write("{}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("notification_rules.json"));
            zos.write(rulesWriter.toString().getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("command_aliases.json"));
            zos.write("{}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            UUID uuid = UUID.randomUUID();
            zos.putNextEntry(new ZipEntry("servers/server-" + uuid + ".json"));
            String oldServerJson = "{\"name\":\"LegacyServer\",\"uuid\":\"" + uuid + "\",\"address\":\"irc.legacy.org\",\"port\":6667}";
            zos.write(oldServerJson.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        assertTrue(BackupManager.verifyBackupFile(zipFile));

        ThemeInfo stalePreset = new ThemeInfo();
        stalePreset.uuid = UUID.randomUUID();
        UserPresetStore.mark(context, stalePreset);
        assertTrue(UserPresetStore.contains(context, stalePreset));

        ServerConfigManager configManager = ServerConfigManager.getInstance(context);
        configManager.deleteAllServers(true);

        BackupManager.restoreBackup(context, zipFile, null);

        List<ServerConfigData> restoredServers = configManager.getServers();
        assertEquals(1, restoredServers.size());

        ServerConfigData legacyServer = restoredServers.get(0);
        assertEquals("LegacyServer", legacyServer.name);
        MonitoredUsersManager manager = new MonitoredUsersManager(legacyServer);
        assertTrue(manager.getMonitoredUsers().isEmpty());
        // A legacy archive without the interface preset category cannot be a
        // deletion instruction for an existing local preset.
        assertTrue(UserPresetStore.contains(context, stalePreset));
    }

    @Test
    public void backupPreservesInactivePresetAssetsAndActiveBackground() throws Exception {
        // Robolectric may reuse a singleton that points at another test's filesDir.
        // The metadata, preset assets and active background must belong to this sandbox.
        org.robolectric.util.ReflectionHelpers.setStaticField(SettingsHelper.class, "mInstance", null);
        SettingsHelper.getInstance(context);
        org.robolectric.util.ReflectionHelpers.setStaticField(
                io.mrarm.irc.util.theme.ThemeManager.class, "instance", null);
        io.mrarm.irc.util.theme.ThemeManager manager =
                io.mrarm.irc.util.theme.ThemeManager.getInstance(context);
        assertEquals(new File(context.getFilesDir(), "themes"), manager.getThemesDir());
        ThemeInfo theme = new ThemeInfo();
        theme.name = "Inactive preset";
        theme.base = "default";
        theme.formatVersion = io.mrarm.irc.util.theme.ThemeArchive.FORMAT_VERSION;
        theme.chat = new ThemeInfo.ChatSection();
        theme.chat.backgroundType = ChatBackgroundSettings.TYPE_IMAGE;
        theme.assets.put(ThemeInfo.ASSET_CHAT_BACKGROUND, "assets/background");
        manager.saveTheme(theme);
        File asset = new File(context.getFilesDir(),
                "themes/assets/" + theme.uuid + "/background");
        byte[] presetImage = new byte[]{1, 2, 3};
        byte[] activeImage = new byte[]{4, 5, 6};
        asset.getParentFile().mkdirs();
        Files.write(asset.toPath(), presetImage);
        ChatBackgroundSettings.storeImage(context, new java.io.ByteArrayInputStream(activeImage));
        File backup = new File(temporaryFolder.getRoot(), "preset-assets.zip");
        try {
            BackupManager.createBackup(context, backup, null);
            try (ZipFile zip = new ZipFile(backup)) {
                assertNotNull(zip.getFileHeader("themes/theme-" + theme.uuid + ".json"));
                assertNotNull(zip.getFileHeader("themes/assets/" + theme.uuid + "/background"));
                assertNotNull(zip.getFileHeader("interface/chat-background"));
            }
            manager.deleteTheme(theme);
            assertFalse(asset.exists());
            ChatBackgroundSettings.resetToThemeDefault(context);
            BackupManager.restoreBackup(context, backup, null);
            assertNotNull(manager.getCustomTheme(theme.uuid));
            assertArrayEquals(presetImage, Files.readAllBytes(asset.toPath()));
            assertArrayEquals(activeImage, Files.readAllBytes(
                    ChatBackgroundSettings.getImageFile(context).toPath()));
            assertEquals(ChatBackgroundSettings.TYPE_IMAGE, ChatBackgroundSettings.getType(context));
        } finally {
            manager.deleteTheme(theme);
            ChatBackgroundSettings.resetToThemeDefault(context);
        }
    }

    @Test
    public void corruptLuaManifestIsRejectedBeforeChangingPreferences() throws Exception {
        File backup = new File(temporaryFolder.getRoot(), "bad-lua.zip");
        String key = "backup_preflight_test";
        DefaultPreferences.get(context).edit().putString(key, "old").commit();
        BackupManager.createBackup(context, backup, null);
        try (ZipFile zip = new ZipFile(backup)) {
            net.lingala.zip4j.model.ZipParameters params =
                    new net.lingala.zip4j.model.ZipParameters();
            params.setFileNameInZip("lua_scripts/index.json");
            zip.addStream(new java.io.ByteArrayInputStream(
                    "{".getBytes(StandardCharsets.UTF_8)), params);
        }
        DefaultPreferences.get(context).edit().putString(key, "current").commit();
        try {
            BackupManager.restoreBackup(context, backup, null);
            fail("Invalid Lua manifest accepted");
        } catch (IOException expected) {
            assertEquals("current", DefaultPreferences.get(context).getString(key, null));
        }
    }


    private ServerConfigData createOrderedServer(String name) throws IOException {
        ServerConfigData data = new ServerConfigData();
        data.uuid = UUID.randomUUID();
        data.name = name;
        data.address = "irc.example.org";
        data.port = 6667;
        ServerConfigManager.getInstance(context).saveServer(data);
        return data;
    }

    @Test
    public void restoreResultContainsOnlyServerProfilesFromTheSelectedBackup() throws Exception {
        ServerConfigData fromBackup = createOrderedServer("From backup");
        File backup = temporaryFolder.newFile("restore-profile-scope.zip");
        backup.delete();
        BackupManager.createBackup(context, backup, null);
        ServerConfigData localOnly = createOrderedServer("Local only");

        List<ServerConfigData> selective = BackupManager.restoreBackup(context, backup, null,
                java.util.Collections.singleton("servers"));
        assertEquals(1, selective.size());
        assertEquals(fromBackup.uuid, selective.get(0).uuid);
        assertNotNull(ServerConfigManager.getInstance(context).findServer(localOnly.uuid));

        List<ServerConfigData> complete = BackupManager.restoreBackup(context, backup, null);
        assertEquals(1, complete.size());
        assertEquals(fromBackup.uuid, complete.get(0).uuid);
        assertNotNull(ServerConfigManager.getInstance(context).findServer(localOnly.uuid));
    }

    private List<UUID> currentServerOrder() {
        List<UUID> order = new ArrayList<>();
        for (ServerConfigData data : ServerConfigManager.getInstance(context).getServers())
            order.add(data.uuid);
        return order;
    }

    @Test public void restorePreservesSavedOrderOverExistingServerOrder() throws Exception {
        ServerConfigManager manager = ServerConfigManager.getInstance(context);
        ServerConfigData first = createOrderedServer("first");
        ServerConfigData second = createOrderedServer("second");
        List<UUID> expected = java.util.Arrays.asList(second.uuid, first.uuid);
        List<UUID> reversed = java.util.Arrays.asList(first.uuid, second.uuid);
        manager.saveServerOrder(expected);
        File backup = new File(temporaryFolder.getRoot(), "ordered.zip");
        BackupManager.createBackup(context, backup, null);
        try (ZipFile zip = new ZipFile(backup)) {
            assertNotNull(zip.getFileHeader("server_order.json"));
        }
        manager.saveServerOrder(reversed);
        BackupManager.restoreBackup(context, backup, null);
        assertEquals(expected, currentServerOrder());
        // Use the directory owned by the active manager, not a separately resolved
        // application files directory (Robolectric may retain the manager across tests).
        File orderFile = new File(manager.getServerSSLCertsFile(first.uuid).getParentFile(),
                "server_order.json");
        ServerConfigManager.ServerOrderData persisted = SettingsHelper.getGson().fromJson(
                new String(new android.util.AtomicFile(orderFile).readFully(), StandardCharsets.UTF_8),
                ServerConfigManager.ServerOrderData.class);
        assertEquals(java.util.Arrays.asList(second.uuid.toString(), first.uuid.toString()),
                persisted.order);

        // Older backups have no explicit order; use their server-entry order.
        try (ZipFile zip = new ZipFile(backup)) {
            zip.removeFile("server_order.json");
            zip.removeFile(io.mrarm.irc.util.BackupManifest.PATH);
        }
        manager.saveServerOrder(reversed);
        BackupManager.restoreBackup(context, backup, null);
        assertEquals(expected, currentServerOrder());
    }

    @Test public void malformedServerOrderFailsBeforeLiveChanges() throws Exception {
        ServerConfigManager manager = ServerConfigManager.getInstance(context);
        ServerConfigData first = createOrderedServer("first");
        ServerConfigData second = createOrderedServer("second");
        List<UUID> expected = java.util.Arrays.asList(first.uuid, second.uuid);
        String key = "backup_order_preflight";
        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        List<List<UUID>> invalidOrders = java.util.Arrays.asList(
                java.util.Arrays.asList(first.uuid, first.uuid),
                java.util.Arrays.asList(first.uuid, UUID.randomUUID()),
                java.util.Collections.singletonList(first.uuid));
        try {
            for (int i = 0; i < invalidOrders.size(); i++) {
                prefs.edit().putString(key, "backup").commit();
                File backup = malformedBackup("bad-order-" + i, "server_order.json",
                        SettingsHelper.getGson().toJson(invalidOrders.get(i)).getBytes(StandardCharsets.UTF_8));
                prefs.edit().putString(key, "current").commit();
                try {
                    BackupManager.restoreBackup(context, backup, null);
                    fail("Invalid order accepted");
                } catch (IOException expectedFailure) {
                    assertEquals("current", prefs.getString(key, null));
                    assertEquals(expected, currentServerOrder());
                }
            }
        } finally {
            prefs.edit().remove(key).commit();
        }
    }

    private File malformedBackup(String name, String entry, byte[] replacement) throws Exception {
        File backup = new File(temporaryFolder.getRoot(), name + ".zip");
        BackupManager.createBackup(context, backup, null);
        try (ZipFile zip = new ZipFile(backup)) {
            net.lingala.zip4j.model.ZipParameters params = new net.lingala.zip4j.model.ZipParameters();
            params.setFileNameInZip(entry);
            zip.addStream(new java.io.ByteArrayInputStream(replacement), params);
        }
        return backup;
    }

    @Test public void invalidPortableSectionsFailBeforePreferencesAndServersChange() throws Exception {
        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        String key = "backup_preflight_portable";
        ServerConfigData retained = new ServerConfigData();
        retained.uuid = UUID.randomUUID(); retained.name = "retained";
        retained.address = "irc.example.org"; retained.port = 6667;
        ServerConfigManager manager = ServerConfigManager.getInstance(context);
        manager.saveServer(retained);
        String[] entries = {"preferences.json", "notification_rules.json", "command_aliases.json",
                "servers/server-" + UUID.randomUUID() + ".json"};
        String[] invalid = {"{\"good\":true,\"bad\":{}}", "{\"version\":1}", "{\"userAliases\":[null]}",
                "{\"name\":\"wrong\",\"uuid\":\"" + retained.uuid + "\"}"};
        try {
            for (int i = 0; i < entries.length; i++) {
                prefs.edit().putString(key, "backup").commit();
                File backup = malformedBackup("bad-section-" + i, entries[i], invalid[i].getBytes(StandardCharsets.UTF_8));
                prefs.edit().putString(key, "current").commit();
                try {
                    BackupManager.restoreBackup(context, backup, null);
                    fail("Accepted invalid section: " + entries[i]);
                } catch (IOException expected) {
                    assertEquals("current", prefs.getString(key, null));
                    assertSameServer(retained, manager);
                }
            }
        } finally {
            prefs.edit().remove(key).commit();
            manager.deleteServer(retained, false);
        }
    }

    private static void assertSameServer(ServerConfigData expected, ServerConfigManager manager) {
        assertNotNull(manager.findServer(expected.uuid));
        assertEquals(expected.name, manager.findServer(expected.uuid).name);
    }

    @Test public void knownPreferenceTypesAreValidatedBeforeCommit() throws Exception {
        com.google.gson.JsonObject types = new com.google.gson.JsonObject();
        try {
            BackupManager.preparePreferences(context, new java.io.StringReader(
                    "{\"" + ChatSettings.PREF_SEPARATE_STATUS_MESSAGES + "\":\"invalid\"}"), types);
            fail("Accepted a string in a boolean preference");
        } catch (IOException expected) { }
    }

    @Test public void handwrittenPreferenceTypesAreValidatedOnFreshDevice() throws Exception {
        com.google.gson.JsonObject types = new com.google.gson.JsonObject();
        types.addProperty(ChatBackgroundSettings.PREF_IMAGE_REVISION, "int");
        java.util.Map<String,Object> values = BackupManager.preparePreferences(context,
                new java.io.StringReader("{\"" + ChatBackgroundSettings.PREF_ZOOM + "\":2,\""
                        + ChatBackgroundSettings.PREF_IMAGE_REVISION + "\":7,\""
                        + QuickCommandSettings.PREF_ENABLED + "\":false}"), types);
        assertEquals(Float.valueOf(2f), values.get(ChatBackgroundSettings.PREF_ZOOM));
        assertEquals(Long.valueOf(7), values.get(ChatBackgroundSettings.PREF_IMAGE_REVISION));
        assertEquals(Boolean.FALSE, values.get(QuickCommandSettings.PREF_ENABLED));
        String[] invalid = {
                "{\"" + ChatBackgroundSettings.PREF_ZOOM + "\":\"invalid\"}",
                "{\"" + MessageFormatSettings.PREF_MESSAGE_AVATARS + "\":1}",
                "{\"" + RightClockSettings.PREF_MESSAGE_TIME_RIGHT + "\":\"true\"}",
                "{\"" + SharingSettings.PREF_UPLOADS + "\":\"false\"}",
                "{\"" + QuickCommandSettings.PREF_YOUTUBE_TRIGGER + "\":true}"
        };
        for (String json : invalid) {
            try {
                BackupManager.preparePreferences(context, new java.io.StringReader(json),
                        new com.google.gson.JsonObject());
                fail("Invalid preference type accepted: " + json);
            } catch (IOException expected) { }
        }
    }

    @Test public void restoredPresetKeepsItsLabelAndReloadsLiveFormats() throws Exception {
        io.mrarm.irc.util.theme.AppearancePresetManager manager =
                io.mrarm.irc.util.theme.AppearancePresetManager.getInstance(context);
        manager.applyPreset(io.mrarm.irc.util.theme.AppearancePreset.TERMINAL);
        File backup = new File(temporaryFolder.getRoot(), "appearance-roundtrip.zip");
        assertEquals(io.mrarm.irc.util.theme.AppearancePreset.TERMINAL, manager.getCurrentPreset());
        assertEquals("Preset must be stored in this application's preferences", "terminal",
                DefaultPreferences.get(context).getString("appearance_preset", null));
        BackupManager.createBackup(context, backup, null);
        try (ZipFile zip = new ZipFile(backup);
             java.io.InputStream in = zip.getInputStream(zip.getFileHeader("preferences.json"));
             java.io.Reader reader = new java.io.InputStreamReader(in, StandardCharsets.UTF_8)) {
            assertEquals("terminal", SettingsHelper.getGson().fromJson(reader, com.google.gson.JsonObject.class)
                    .get("appearance_preset").getAsString());
        }
        manager.applyPreset(io.mrarm.irc.util.theme.AppearancePreset.GRAPHIC_LIGHT);
        BackupManager.restoreBackup(context, backup, null);
        assertEquals(io.mrarm.irc.util.theme.AppearancePreset.TERMINAL, manager.getCurrentPreset());
        assertEquals("[HH:mm:ss]", io.mrarm.irc.util.MessageBuilder.getInstance(context)
                .getMessageTimeFormat().toPattern());
        assertEquals(10, DefaultPreferences.get(context).getInt(ChatSettings.PREF_FONT_SIZE, -1));
        DefaultPreferences.get(context).edit().putInt(ChatSettings.PREF_FONT_SIZE, 21).commit();
        assertEquals(io.mrarm.irc.util.theme.AppearancePreset.CUSTOM, manager.getCurrentPreset());
    }

    @Test public void exactPreferenceNumberTypesSurviveRoundTrip() throws Exception {
        String json="{\"longSmall\":7,\"longLarge\":9007199254740993,\"floatWhole\":2,\"floatDecimal\":1.25,\"integer\":-17}";
        com.google.gson.JsonObject types=new com.google.gson.JsonObject();
        types.addProperty("longSmall","long");types.addProperty("longLarge","long");
        types.addProperty("floatWhole","float");types.addProperty("floatDecimal","float");types.addProperty("integer","int");
        java.util.Map<String,Object> parsed=BackupManager.preparePreferences(context,new java.io.StringReader(json),types);
        assertEquals(7L,parsed.get("longSmall"));assertEquals(9007199254740993L,parsed.get("longLarge"));
        assertEquals(2f,(Float)parsed.get("floatWhole"),0);assertEquals(1.25f,(Float)parsed.get("floatDecimal"),0);
        assertEquals(-17,parsed.get("integer"));
    }

    @Test public void failedRestoreSectionDoesNotPublishRulesOrAliases() throws Exception {
        File blocked = temporaryFolder.newFile("blocked-files-directory");
        Context failing = new android.content.ContextWrapper(context) {
            @Override public File getFilesDir() { return blocked; }
            @Override public Context getApplicationContext() { return this; }
        };
        StringWriter original = new StringWriter();
        NotificationRuleManager.saveUserRuleSettings(context, original);
        NotificationRuleManager.UserRuleSettings replacement = NotificationRuleManager.prepareUserRuleSettings(
                new java.io.StringReader(original.toString()));
        List<NotificationRule> live = NotificationRuleManager.getUserRules(context);
        replacement.userRules.add(new NotificationRule("backup-only", NotificationRule.AppliesToEntry.any(), "hello"));
        assertFalse(NotificationRuleManager.restoreUserRuleSettings(failing, replacement));
        org.junit.Assert.assertSame(live, NotificationRuleManager.getUserRules(context));
        for (NotificationRule rule : live) assertFalse("backup-only".equals(rule.getName()));

        CommandAliasManager aliases = new CommandAliasManager(failing);
        CommandAliasManager.CommandAlias current = CommandAliasManager.CommandAlias.raw("current", "<text>", "NOTICE ${text}");
        aliases.getUserAliases().add(current);
        List<CommandAliasManager.CommandAlias> imported = java.util.Collections.singletonList(
                CommandAliasManager.CommandAlias.raw("incoming", "<text>", "NOTICE ${text}"));
        assertFalse(aliases.restoreUserSettings(imported));
        assertEquals(1, aliases.getUserAliases().size());
        org.junit.Assert.assertSame(current, aliases.getUserAliases().get(0));
    }

    @Test public void generalBackupExcludesOperationalUnreadCounters() throws Exception {
        File archive = new File(temporaryFolder.getRoot(), "without-unread-counters.zip");
        BackupManager.createBackup(context, archive, null);
        try (ZipFile zip = new ZipFile(archive)) {
            assertNull(zip.getFileHeader("notification-count.db"));
            io.mrarm.irc.util.BackupArchive checked = new io.mrarm.irc.util.BackupArchive(zip);
            checked.validateIntegrity();
            assertNotNull(checked.manifest());
            assertTrue(checked.manifest().present("servers"));
        }
    }

    @Test public void legacyBackupMissingSectionsLeavesLocalValuesUntouched() throws Exception {
        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        prefs.edit().putString("legacy_restore_keep", "local").putString(QuickCommandSettings.PREF_TMDB_KEY, "before").commit();
        File archive = new File(temporaryFolder.getRoot(), "partial-legacy.zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("preferences.json"));
            zip.write(("{\""+QuickCommandSettings.PREF_TMDB_KEY+"\":\"incoming\"}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertTrue(BackupManager.verifyBackupFile(archive));
        BackupManager.restoreBackup(context, archive, null);
        assertEquals("local", prefs.getString("legacy_restore_keep", null));
        assertEquals("incoming", prefs.getString(QuickCommandSettings.PREF_TMDB_KEY, null));
        prefs.edit().remove("legacy_restore_keep").remove(QuickCommandSettings.PREF_TMDB_KEY).commit();
    }

    @Test public void failedLiveRestoreKeepsProtectionAndDisablesMaintenanceUntilExplicitRetry() throws Exception {
        ServerConfigData server = createOrderedServer("Restore failure");
        String protection = io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX + server.uuid;
        io.mrarm.irc.identity.IdentityArchive identities=io.mrarm.irc.identity.IdentityArchive.get(context);
        io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,true);assertTrue(identities.clear());
        long now=System.currentTimeMillis();
        io.mrarm.irc.identity.IdentityRecognition.Sample sample=new io.mrarm.irc.identity.IdentityRecognition.Sample(
                "network:restore-failure",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"protected","ident","host","acct",now);
        assertTrue(identities.recordRecognitionBatch(java.util.Collections.singletonList(
                new io.mrarm.irc.identity.IdentityRecognition.Event(sample)),identities.generation()));
        String protectedOwner=identities.archiveInstance()+"/identity/"+identities.findConsolidatedIdentity(sample,now);
        android.content.SharedPreferences prefs = DefaultPreferences.get(context);
        prefs.edit().putStringSet(protection, java.util.Collections.singleton(protectedOwner)).commit();
        File backup = new File(temporaryFolder.getRoot(), "interrupted-restore.zip");
        BackupManager.createBackup(context, backup, null);
        File config = new File(ServerConfigManager.getInstance(context)
                .getServerSSLCertsFile(server.uuid).getParentFile(), "server-" + server.uuid + ".json");
        File blocked = new File(config.getPath() + ".new");
        io.mrarm.irc.util.FilePersistence.cleanupTree(blocked);
        assertTrue(blocked.mkdir());
        File child = new File(blocked, "keep");
        assertTrue(child.createNewFile());
        try {
            try {
                BackupManager.restoreBackup(context, backup, null);
                fail("Expected live restore failure");
            } catch (IOException expected) {
                assertTrue(RestoreSafety.isIncomplete(context));
                assertTrue(RestoreSafety.shouldWarn(context));
                assertEquals(java.util.Collections.singleton(protectedOwner), prefs.getStringSet(protection, null));
                assertNull(RestoreSafety.tryMaintenance(context));
                io.mrarm.irc.identity.PrivateHistoryManager.reconcileProtections(context,
                        server.uuid, java.util.Collections.emptySet());
                assertTrue(prefs.contains(protection));
            }
        } finally {
            child.delete();
            blocked.delete();
        }
        BackupManager.restoreBackup(context, backup, null);
        assertFalse(RestoreSafety.isIncomplete(context));
        assertTrue(prefs.contains(protection));
        try (RestoreSafety.Maintenance lease = RestoreSafety.tryMaintenance(context)) {
            assertNotNull(lease);
        }
        prefs.edit().remove(protection).commit();identities.clear();io.mrarm.irc.identity.IdentityArchiveSettings.setEnabled(context,false);
    }

    @Test public void invalidArchiveDoesNotStartRecoverySession() throws Exception {
        File invalid = temporaryFolder.newFile("invalid-archive.zip");
        try {
            BackupManager.restoreBackup(context, invalid, null);
            fail("Invalid backup accepted");
        } catch (IOException expected) {
            assertFalse(RestoreSafety.isIncomplete(context));
        }
    }
}
