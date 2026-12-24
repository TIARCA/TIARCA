package io.mrarm.irc.identity;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class PrivateHistoryRouterTest {
    private Context context;
    private IdentityArchive archive;
    private long now;
    private static final IRCCaseMapping RFC=IRCCaseMapping.RFC1459;

    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("private_history_views_server",Context.MODE_PRIVATE).edit().clear().commit();
        archive=new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);
        IdentityArchiveSettings.setRetentionDays(context,30);
        IdentityArchiveSettings.setExpiryDays(context,30);
        now=System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION)
                .remove(IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }
    private IdentityRecognition.Sample sample(String network,IRCCaseMapping mapping,String nick,String account,long at) {
        return new IdentityRecognition.Sample(network,mapping,nick,"distinctIdent","host",account,at);
    }

    private void markInventoryReady() {
        archive.finishQuotaPinInventory(archive.archiveInstance(),IdentityArchive.generation());
    }

    @Test public void writingPinsAnUnkeyedOwnerBeforeMaintenanceCanExpireIt() {
        IdentityRecognition.Sample peer=new IdentityRecognition.Sample("other",RFC,
                "Guest1","guest","localhost","*",now-31L*86400000L);
        assertTrue(IdentityRecognition.keys(peer).isEmpty());
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolveForWrite(
                archive,peer,IdentityArchive.generation(),true,true,"server");
        assertNotNull(scope);
        long id=archive.findObservationNode(peer);
        assertTrue(id>0);
        assertTrue(archive.retained(id));
        markInventoryReady(); archive.maintain(now,true,false);
        assertNotNull(archive.readIdentity(id));
        assertTrue(PrivateHistoryRouter.storedScope(archive,scope.owner,now).visibleOwners.contains(scope.owner));
    }
    @Test public void privateHistoryUsesAccountAnchorAcrossNicknameChangesAndExpiry() {
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","Marylean",now),IdentityArchive.generation());
        assertNotNull(first);
        assertTrue(first.owner.contains("/account/"));
        // Simulate the storage before-write callback for a real retained PVT.
        archive.pinPrivateOwner("server1",first.owner);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_away","Marylean",now+1000),IdentityArchive.generation());
        assertEquals(first.owner,second.owner);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope reused=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","someoneElse",now+2000),IdentityArchive.generation());
        assertTrue(reused.visibleOwners.contains(first.owner));
        markInventoryReady(); archive.maintain(now+60L*86400000L,true);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope later=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_again","Marylean",now+60L*86400000L+1000),IdentityArchive.generation());
        assertEquals(first.owner,later.owner);
    }

    @Test public void differentAccountsAndProviderMatchShareAllStoredOwners() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample a=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","firstIdent","SimosNap-a.example.net","account_a",now);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","secondIdent","SimosNap-b.example.net","account_b",now+1);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,a,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,b,g);
        assertNotEquals(first.owner,second.owner);
        assertTrue(second.visibleOwners.contains(first.owner));
        assertEquals(second.visibleOwners,PrivateHistoryRouter.resolve(archive,a,g).visibleOwners);
        archive.close();
        assertEquals(second.visibleOwners,PrivateHistoryRouter.storedScope(archive,first.owner,now+2).visibleOwners);
        assertEquals(second.visibleOwners,PrivateHistoryRouter.storedScope(archive,second.owner,now+2).visibleOwners);
        IdentityRecognition.Sample other=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","thirdIdent","SimosNap-c.other.net","account_c",now+3);
        assertFalse(PrivateHistoryRouter.resolve(archive,other,g).visibleOwners.contains(first.owner));
    }

    @Test public void neutralMessagesAndMoreThanOneBatchOfSessionsRemainVisible() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample a=sample("one",RFC,"Clarice","account_a",now);
        IdentityRecognition.Sample b=sample("one",RFC,"Clarice","account_b",now+1);
        IdentityRecognition.Sample unknown=sample("one",RFC,"Clarice",null,now+2);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,a,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,b,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope neutral=PrivateHistoryRouter.resolve(archive,unknown,g);
        assertNotNull(neutral);assertTrue(neutral.owner.contains("/node/"));
        assertTrue(neutral.visibleOwners.contains(first.owner));
        assertTrue(neutral.visibleOwners.contains(second.owner));
        java.util.Set<String> sessions=new java.util.HashSet<>();
        for(int i=0;i<130;i++){
            IdentityRecognition.Sample peer=sample("one",RFC,"Other"+i,"*",now+3);
            io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolve(archive,peer,g);
            String session="session/"+i;
            assertTrue(archive.linkPrivateSession("server",session,scope.owner));
            sessions.add(session);
        }
        archive.close();
        assertTrue(PrivateHistoryRouter.resolve(archive,unknown,g).visibleOwners.containsAll(sessions));
        assertEquals(PrivateHistoryRouter.resolve(archive,a,g).visibleOwners,
                PrivateHistoryRouter.resolve(archive,b,g).visibleOwners);
    }

    @Test public void referencedDifferentAccountsKeepTheirProviderBridgeAfterExpiry() {
        long g=IdentityArchive.generation(),later=now+31L*86400000L;
        IdentityRecognition.Sample a=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","firstIdent","SimosNap-a.example.net","account_a",now);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","secondIdent","SimosNap-b.example.net","account_b",now+1);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,a,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,b,g);
        archive.pinPrivateOwner("server",first.owner);
        archive.pinPrivateOwner("server",second.owner);
        markInventoryReady(); archive.maintain(later,true);
        archive.close();
        assertTrue(PrivateHistoryRouter.storedScope(archive,first.owner,later).visibleOwners.contains(second.owner));
        archive.reconcilePrivateOwners("server",Collections.singleton(first.owner));
        markInventoryReady(); archive.maintain(later,true);
        assertFalse(PrivateHistoryRouter.storedScope(archive,first.owner,later).visibleOwners.contains(second.owner));
    }

    @Test public void merelyResolvingPrivateScopeDoesNotKeepUnusedAccountForever() {
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","Marylean",now),IdentityArchive.generation());
        assertNotNull(first);
        assertTrue(first.owner.contains("/account/"));
        long future=now+31L*86400000L;
        markInventoryReady(); archive.maintain(future,true);
        assertNull(archive.findAccountAnchor("one",RFC,"Marylean"));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope later=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_again","Marylean",future),IdentityArchive.generation());
        assertNotNull(later);
        assertTrue(later.owner.contains("/account/"));
        assertNotEquals(first.owner,later.owner);
    }

    @Test public void privateHistoryProjectsStrongRelatedNodesAndHonorsBlockedEvidence() {
        IdentityRecognition.Sample first=sample("one",RFC,"First","*",now);
        IdentityRecognition.Sample next=sample("one",RFC,"Second","*",now+1000);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,IdentityArchive.generation());
        io.mrarm.chatlib.android.storage.PrivateHistoryScope b=PrivateHistoryRouter.resolve(archive,next,IdentityArchive.generation());
        assertNotEquals(a.owner,b.owner);
        assertTrue(b.visibleOwners.contains(a.owner));
        long node=archive.findObservationNode(next);
        for(IdentityRecognition.Key k:IdentityRecognition.keys(next))
            if(k.kind==IdentityRecognition.Kind.HOST_IDENT)archive.suppressKey(node,k.kind.name(),k.value(),true);
        b=PrivateHistoryRouter.resolve(archive,next,IdentityArchive.generation());
        assertFalse(b.visibleOwners.contains(a.owner));
    }

    @Test public void largeStrongComponentDoesNotHideVerifiedPrivateHistory() {
        long g=IdentityArchive.generation();
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        for(int i=0;i<80;i++)
            events.add(new IdentityRecognition.Event(sample("one",RFC,"Nick"+i,"*",now+i)));
        IdentityRecognition.Sample foreign=sample("one",RFC,"Other","differentAccount",now+100);
        events.add(new IdentityRecognition.Event(foreign));
        assertTrue(archive.recordRecognitionBatch(events,g));
        IdentityRecognition.Sample first=sample("one",RFC,"Nick0","*",now+200);
        long foreignId=archive.findObservationNode(foreign);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolve(archive,first,g);
        assertNotNull(scope);
        assertEquals(82,scope.visibleOwners.size());
        assertTrue(scope.visibleOwners.contains(archive.archiveInstance()+"/node/"+foreignId));
        long firstId=archive.findObservationNode(first);
        for(IdentityRecognition.Key k:IdentityRecognition.keys(first))
            if(k.kind==IdentityRecognition.Kind.HOST_IDENT)archive.suppressKey(firstId,k.kind.name(),k.value(),true);
        assertEquals(1,PrivateHistoryRouter.resolve(archive,first,g).visibleOwners.size());
    }

    @Test public void batchedPrivateGraphUsesSameOrComponentAsModeration() {
        long generation=IdentityArchive.generation();
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        IdentityRecognition.Sample[] peers=new IdentityRecognition.Sample[140];
        for(int i=0;i<peers.length;i++) {
            peers[i]=sample("one",RFC,"Nick"+i,"*",now);
            events.add(new IdentityRecognition.Event(peers[i]));
        }
        IdentityRecognition.Sample linked=new IdentityRecognition.Sample("one",RFC,"Nick139",
                "distinctIdent","newhost","*",now);
        IdentityRecognition.Sample foreign=sample("one",RFC,"Foreign","otheraccount",now);
        IdentityRecognition.Sample behindForeign=new IdentityRecognition.Sample("one",RFC,"Foreign",
                "distinctIdent","thirdhost","*",now);
        IdentityRecognition.Sample anotherNetwork=sample("two",RFC,"Nick0","*",now);
        events.add(new IdentityRecognition.Event(peers[139],linked,IdentityRecognition.Kind.CHGHOST));
        events.add(new IdentityRecognition.Event(foreign,behindForeign,IdentityRecognition.Kind.CHGHOST));
        events.add(new IdentityRecognition.Event(anotherNetwork));
        assertTrue(archive.recordRecognitionBatch(events,generation));
        long root=archive.findObservationNode(peers[0]);
        long linkedId=archive.findObservationNode(linked),foreignId=archive.findObservationNode(foreign);
        long behindId=archive.findObservationNode(behindForeign);
        assertTrue(root>0&&linkedId>0&&foreignId>0&&behindId>0);
        java.util.List<Long> pvt=archive.moderationComponentIds(root,now);
        assertEquals(143,pvt.size());
        assertTrue(pvt.contains(linkedId));
        assertTrue(pvt.contains(foreignId));
        assertTrue(pvt.contains(behindId));
        assertFalse(pvt.contains(archive.findObservationNode(anotherNetwork)));
        java.util.List<Long> moderation=archive.moderationComponentIds(root,now);
        assertTrue(moderation.contains(foreignId));
        assertTrue(moderation.contains(behindId));
        archive.suppressTransition(archive.findObservationNode(peers[139]),linkedId,"CHGHOST",true);
        // Another valid criterion (NICK_IDENT) keeps the component connected.
        assertTrue(archive.moderationComponentIds(root,now).contains(linkedId));
        for(IdentityRecognition.Key key:IdentityRecognition.keys(linked))
            if(key.kind==IdentityRecognition.Kind.NICK_IDENT)
                archive.suppressKey(linkedId,key.kind.name(),key.value(),true);
        assertFalse(archive.moderationComponentIds(root,now).contains(linkedId));
    }

    @Test public void manyOpenUnresolvedConversationsKeepTheirOwnScopeUntilClosed() {
        io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
        PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->"one","server");
        String first=router.capture("Nick0",null).get().owner;
        for(int i=1;i<600;i++)router.capture("Nick"+i,null).get();
        assertEquals(first,router.capture("Nick0",null).get().owner);
        router.closeConversation("Nick0");
        assertNotEquals(first,router.capture("Nick0",null).get().owner);
    }

    @Test public void offlineReconnectRestoresOnlyThePriorTabAndNeverRoutesNewWritesToIt() {
        IdentityArchive shared=IdentityArchive.get(context);
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            io.mrarm.chatlib.irc.IrcIdentityCache cache=data.getIdentityCache();
            String[] network={"one"};
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->network[0],"server");
            cache.note("Peer","ident","host","acct");
            String owner=router.captureVerifiedPeer("Peer").get().owner;
            router.reset();
            cache.clear();
            router.reset(); // another failed connection before WHOIS completes
            router.reset();
            assertEquals(owner,router.capture("Peer",null).get().owner);
            network[0]="two";
            assertFalse(router.restoreOfflineView("Peer"));
            network[0]="one";
            assertTrue(router.restoreOfflineView("Peer"));
            assertEquals(owner,router.capture("Peer",null).get().owner);
            io.mrarm.chatlib.dto.MessageInfo outgoing=new io.mrarm.chatlib.dto.MessageInfo(
                    new io.mrarm.chatlib.dto.MessageSenderInfo("Me",null,null,null,null),
                    new java.util.Date(),"test",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL);
            assertNotEquals(owner,router.capture("Peer",outgoing).get().owner);
            cache.memberJoined("#room","Peer");
            assertNotEquals(owner,router.capture("Peer",null).get().owner);
            assertFalse(router.restoreOfflineView("Peer"));
        } finally {shared.clear();}
    }

    @Test public void privateViewSurvivesRouterRecreationButIsNeverUsedForNewWrites() {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        try {
            io.mrarm.chatlib.irc.ServerConnectionData first=new io.mrarm.chatlib.irc.ServerConnectionData();
            first.getIdentityCache().note("Peer","ident","host","acct");
            String owner=new PrivateHistoryRouter(context,first,()->"one","server")
                    .captureVerifiedPeer("Peer").get().owner;
            io.mrarm.chatlib.irc.ServerConnectionData second=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter reopened=new PrivateHistoryRouter(context,second,()->"one","server");
            assertEquals(owner,reopened.capture("Peer",null).get().owner);
            io.mrarm.chatlib.dto.MessageInfo outgoing=new io.mrarm.chatlib.dto.MessageInfo(null,
                    new java.util.Date(),"new",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL);
            assertNotEquals(owner,reopened.capture("Peer",outgoing).get().owner);
            second.getIdentityCache().memberJoined("#room","Peer");
            assertNotEquals(owner,reopened.capture("Peer",null).get().owner);
            reopened.closeConversation("Peer");
            second.getIdentityCache().clear();
            assertNotEquals(owner,reopened.capture("Peer",null).get().owner);
        } finally {shared.clear();}
    }

    @Test public void savedOfflineViewCannotAuthorizeAReusedNickname() {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        try {
            io.mrarm.chatlib.irc.ServerConnectionData first=new io.mrarm.chatlib.irc.ServerConnectionData();
            first.getIdentityCache().note("Peer","firstIdent","first.invalid","firstAccount");
            String owner=new PrivateHistoryRouter(context,first,()->"one","server")
                    .captureVerifiedPeer("Peer").get().owner;
            io.mrarm.chatlib.irc.ServerConnectionData second=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter reopened=new PrivateHistoryRouter(context,second,()->"one","server");
            assertEquals(owner,reopened.capture("Peer",null).get().owner);
            second.getIdentityCache().memberJoined("#room","Peer");
            second.getIdentityCache().note("Peer","secondIdent","second.invalid","secondAccount");
            io.mrarm.chatlib.android.storage.PrivateHistoryScope replacement=
                    reopened.captureVerifiedPeer("Peer").get();
            assertNotEquals(owner,replacement.owner);
            assertFalse(replacement.visibleOwners.contains(owner));
        } finally {shared.clear();}
    }

    @Test public void committedTemporaryHistorySurvivesReconnectWithoutAuthorizingNickReuse() throws Exception {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        File dir=new File(context.getCacheDir(),"pvt-pending-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(dir);
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->"one","server");
            storage.setPrivateHistoryRouter(router::capture);
            data.getIdentityCache().memberJoined("#room","Peer");
            storage.addMessage("Peer",new io.mrarm.chatlib.dto.MessageInfo(null,
                    new java.util.Date(),"pending",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            router.forget("Peer");
            data.getIdentityCache().clear();
            assertEquals("pending",storage.getMessages("Peer",20,null,null,null,null).get()
                    .getMessages().get(0).getMessage());
            router.reset();
            assertTrue(router.restoreOfflineView("Peer"));
            assertEquals("pending",storage.getMessages("Peer",20,null,null,null,null).get()
                    .getMessages().get(0).getMessage());
            PrivateHistoryRouter reopened=new PrivateHistoryRouter(context,data,()->"one","server");
            storage.setPrivateHistoryRouter(reopened::capture);
            assertEquals(1,storage.getMessages("Peer",20,null,null,null,null).get().getMessages().size());
            data.getIdentityCache().memberJoined("#room","Peer");
            data.getIdentityCache().note("Peer","other","other.invalid","otherAccount");
            reopened.captureVerifiedPeer("Peer").get();
            assertTrue(storage.getMessages("Peer",20,null,null,null,null).get().getMessages().isEmpty());
        } finally {
            storage.dispose();
            File[] files=dir.listFiles();
            if(files!=null)for(File file:files)file.delete();
            dir.delete();
            shared.clear();
        }
    }

    @Test public void liveMembershipRecoversTemporaryHistoryButNickReuseDoesNot() {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->"one","server");
            io.mrarm.chatlib.irc.IrcIdentityCache cache=data.getIdentityCache();
            io.mrarm.chatlib.dto.MessageInfo outgoing=new io.mrarm.chatlib.dto.MessageInfo(null,
                    new java.util.Date(),"outgoing",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL);
            cache.memberJoined("#room","Nick");
            String old=router.capture("Nick",outgoing).get().owner;
            cache.memberLeft("#room","Nick");
            cache.memberJoined("#room","Nick");
            String current=router.capture("Nick",outgoing).get().owner;
            assertNotEquals(old,current);
            cache.note("Nick","distinctIdent","host","acct");
            io.mrarm.chatlib.android.storage.PrivateHistoryScope resolved=router.captureVerifiedPeer("Nick").get();
            assertTrue(resolved.owner.contains("/account/"));
            assertTrue(resolved.visibleOwners.contains(current));
            assertFalse(resolved.visibleOwners.contains(old));
        } finally {shared.clear();}
    }

    @Test public void privateRenamePreservesPendingOwnerAndQueuesRecognitionBeforeRead() {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->"one","server");
            io.mrarm.chatlib.irc.IrcIdentityCache cache=data.getIdentityCache();
            io.mrarm.chatlib.dto.MessageInfo outgoing=new io.mrarm.chatlib.dto.MessageInfo(null,
                    new java.util.Date(),"outgoing",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL);
            cache.memberJoined("#room","resilienza");
            java.util.function.Supplier<io.mrarm.chatlib.android.storage.PrivateHistoryScope> queued=
                    router.capture("resilienza",outgoing);
            cache.note("resilienza","distinctIdent","host",null);
            cache.rename("resilienza","resilienza_out");
            Runnable transition=router.capturePrivateNickChange("resilienza","resilienza_out");
            assertNotNull(transition);
            String owner=queued.get().owner;
            transition.run();
            router.forget("resilienza");
            io.mrarm.chatlib.android.storage.PrivateHistoryScope renamed=
                    router.capture("resilienza_out",null).get();
            assertTrue(renamed.visibleOwners.contains(owner));
            cache.memberJoined("#room","resilienza");
            assertFalse(router.capture("resilienza",null).get().visibleOwners.contains(owner));
            cache.rename("resilienza_out","resilienza_again");
            router.capturePrivateNickChange("resilienza_out","resilienza_again").run();
            assertTrue(router.capture("resilienza_again",null).get().visibleOwners.contains(owner));
        } finally {shared.clear();}
    }

    @Test public void privateRenameKeepsActualStoredMessagesInOneView() throws Exception {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        File dir=new File(context.getCacheDir(),"pvt-rename-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(dir);
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->"one","server");
            storage.setPrivateHistoryRouter(router::capture);
            io.mrarm.chatlib.irc.IrcIdentityCache cache=data.getIdentityCache();
            cache.memberJoined("#room","First");
            cache.note("First","distinctIdent","host","*");
            storage.addMessage("First",new io.mrarm.chatlib.dto.MessageInfo(null,
                    new java.util.Date(),"old",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            cache.rename("First","Second");
            storage.queuePrivateTransition(router.capturePrivateNickChange("First","Second"));
            router.forget("First");
            storage.addMessage("Second",new io.mrarm.chatlib.dto.MessageInfo(null,
                    new java.util.Date(),"new",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            assertEquals(2,storage.getMessages("Second",20,null,null,null,null).get().getMessages().size());
            cache.memberJoined("#room","First");
            cache.note("First","otherIdent","other.host","otherAccount");
            assertTrue(storage.getMessages("First",20,null,null,null,null).get().getMessages().isEmpty());
        } finally {
            storage.dispose();
            File[] files=dir.listFiles();
            if(files!=null)for(File file:files)file.delete();
            dir.delete();
            shared.clear();
        }
    }

    @Test public void linkedTemporaryHistorySurvivesReopenAndIsRemovedWithItsLastReference() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=sample("one",RFC,"First","acct",now);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolve(archive,first,g);
        String session="session/"+java.util.UUID.randomUUID();
        assertTrue(archive.linkPrivateSession("server",session,scope.owner));
        archive.close();
        assertTrue(PrivateHistoryRouter.resolve(archive,first,g).visibleOwners.contains(session));
        assertEquals(scope.owner,PrivateHistoryRouter.storedScope(archive,session,now).owner);
        archive.reconcilePrivateOwners("server",Collections.singleton(session));
        markInventoryReady(); archive.maintain(now+60L*86400000L,true);
        assertNotNull(archive.findAccountAnchor("one",RFC,"acct"));
        archive.reconcilePrivateOwners("server",Collections.emptySet());
        assertNull(archive.privateSessionTarget(session));
        markInventoryReady(); archive.maintain(now+60L*86400000L,true);
        assertNull(archive.findAccountAnchor("one",RFC,"acct"));
    }

    @Test public void channelAndPrivateMessagesShareCanonicalColorBeforeRendering() {
        IdentityArchive shared=IdentityArchive.get(context);
        shared.clear();
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            io.mrarm.chatlib.irc.IrcIdentityCache cache=data.getIdentityCache();
            IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(task,delay)->{},(events,g)->true);
            IdentityCollector collector=new IdentityCollector(context,"one",writer,cache);
            data.setPassiveIdentityObserver(collector);
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,()->"one","server");
            cache.note("Nick","distinctIdent","host","*");
            collector.observe(RFC,"Nick","distinctIdent","host","*",null,null,null,null,null,now);
            io.mrarm.chatlib.dto.MessageSenderInfo sender=new io.mrarm.chatlib.dto.MessageSenderInfo(
                    "Nick","distinctIdent","host",null,null,false,true,false,"*");
            io.mrarm.chatlib.dto.MessageInfo first=new io.mrarm.chatlib.dto.MessageInfo(sender,
                    new java.util.Date(),"public",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL);
            assertNull(router.capture("#room",first).get());
            assertTrue(first.getColorIdentityId()>0);
            for(int i=0;i<3;i++) {
                io.mrarm.chatlib.dto.MessageInfo pvt=new io.mrarm.chatlib.dto.MessageInfo(sender,
                        new java.util.Date(),"private",io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL);
                assertNotNull(router.capture("Nick",pvt).get());
                assertEquals(first.getColorIdentityId(),pvt.getColorIdentityId());
            }
        } finally {shared.clear();}
    }

    @Test public void directPrivateRecognitionWorksWithoutPassiveCollection() {
        IdentityArchiveSettings.setEnabled(context,false);
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=sample("one",RFC,"First","acct",now);
        assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(first)),g));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,g);
        assertNotNull(a);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope b=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Second","acct",now+1000),g);
        assertEquals(a.owner,b.owner);
    }

    @Test public void livePrivateMessagesRefreshExistingObservationWithoutPassiveCollection() {
        IdentityArchiveSettings.setEnabled(context,false);
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=sample("one",RFC,"First","acct",now);
        assertNotNull(PrivateHistoryRouter.resolve(archive,first,g));
        long node=archive.findObservationNode(first);
        assertEquals(now,archive.readIdentity(node).lastSeen);
        IdentityRecognition.Sample later=sample("one",RFC,"First","acct",now+1000);
        assertNotNull(PrivateHistoryRouter.resolve(archive,later,g,false));
        assertEquals(now,archive.readIdentity(node).lastSeen);
        assertNotNull(PrivateHistoryRouter.resolve(archive,later,g,true,false));
        assertEquals(now,archive.readIdentity(node).lastSeen);
        assertNotNull(PrivateHistoryRouter.resolve(archive,later,g));
        assertEquals(node,archive.findObservationNode(later));
        assertEquals(now+1000,archive.readIdentity(node).lastSeen);
        assertEquals(now+1000,archive.findAccountAnchor("one",RFC,"acct").lastSeen);
    }

    @Test public void replayCannotCreateLiveIdentityOwnership() {
        IdentityRecognition.Sample replay=sample("one",RFC,"OldReplay","acct",now);
        assertNull(PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation(),false));
        assertEquals(0,archive.findObservationNode(replay));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope known=PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation());
        assertNotNull(known);
        assertEquals(known.owner,PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation(),false).owner);
    }

    @Test public void allCriteriaOfReferencedNodeSurviveExpiryAndRelease() {
        long g=IdentityArchive.generation(),later=now+31L*86400000L;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","guest","SimosNap-a.example.net",null,now);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,g);
        assertTrue(a.owner.contains("/node/"));
        archive.pinPrivateOwner("server1",a.owner);
        archive.pinPrivateOwner("server2",a.owner);
        markInventoryReady(); archive.maintain(later,true);
        IdentityRecognition.Sample second=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","android","SimosNap-b.example.net",null,later);
        assertTrue(PrivateHistoryRouter.resolve(archive,second,g).visibleOwners.contains(a.owner));
        archive.close();
        assertTrue(PrivateHistoryRouter.resolve(archive,second,g).visibleOwners.contains(a.owner));
        archive.reconcilePrivateOwners("server1",Collections.emptySet());
        markInventoryReady(); archive.maintain(later,true);
        assertTrue(PrivateHistoryRouter.resolve(archive,second,g).visibleOwners.contains(a.owner));
        archive.reconcilePrivateOwners("server2",Collections.emptySet());
        markInventoryReady(); archive.maintain(later,true);
        assertFalse(PrivateHistoryRouter.resolve(archive,second,g).visibleOwners.contains(a.owner));
    }

    @Test public void privateOwnerSurvivesExpiryUntilLastHistoryReferenceIsReleased() {
        IdentityRecognition.Sample first=sample("one",RFC,"First","*",now);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,IdentityArchive.generation());
        archive.pinPrivateOwner("server1",a.owner);
        archive.pinPrivateOwner("server2",a.owner);
        long later=now+31L*86400000L;
        markInventoryReady(); archive.maintain(later,true);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope b=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Second","*",later),IdentityArchive.generation());
        assertTrue(b.visibleOwners.contains(a.owner));
        archive.reconcilePrivateOwners("server1",Collections.emptySet());
        markInventoryReady(); archive.maintain(later,true);
        assertTrue(PrivateHistoryRouter.resolve(archive,sample("one",RFC,"Second","*",later),IdentityArchive.generation())
                .visibleOwners.contains(a.owner));
        archive.reconcilePrivateOwners("server2",Collections.emptySet());
        markInventoryReady(); archive.maintain(later,true);
        assertFalse(PrivateHistoryRouter.resolve(archive,sample("one",RFC,"Second","*",later),IdentityArchive.generation())
                .visibleOwners.contains(a.owner));
    }
}
