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

    @Test public void ie2PvtMergeKeepsBothStoredPartitionsVisibleAfterReopen() throws Exception {
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",RFC,"Alice","sameIdent","host-a",null,now);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",RFC,"Bob","sameIdent","host-b",null,now+1);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scopeA=PrivateHistoryRouter.resolve(archive,a,IdentityArchive.generation());
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scopeB=PrivateHistoryRouter.resolve(archive,b,IdentityArchive.generation());
        assertNotEquals(scopeA.owner,scopeB.owner);
        File dir=new File(context.getCacheDir(),"ie2-pvt-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(dir);
        try {
            storage.setPrivateHistoryRouter((nick,message)->nick.equals("Alice")?()->scopeA:()->scopeB);
            storage.addMessage("Alice",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(),"from-a",
                    io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            storage.addMessage("Bob",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(),"from-b",
                    io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            IdentityRecognition.Sample bridge=new IdentityRecognition.Sample("one",RFC,"Alice","sameIdent","host-b",null,now+2);
            io.mrarm.chatlib.android.storage.PrivateHistoryScope merged=PrivateHistoryRouter.resolve(archive,bridge,
                    IdentityArchive.generation());
            assertTrue(merged.visibleOwners.contains(scopeA.owner));
            assertTrue(merged.visibleOwners.contains(scopeB.owner));
            archive.close();
            merged=PrivateHistoryRouter.storedScope(archive,scopeA.owner,now+2);
            assertTrue(merged.visibleOwners.contains(scopeB.owner));
            io.mrarm.chatlib.android.storage.PrivateHistoryScope reopened=merged;
            storage.setPrivateHistoryRouter((nick,message)->()->reopened);
            assertEquals(2,storage.getMessages("Alice",20,null,null,null,null).get().getMessages().size());
        } finally {
            storage.dispose();
            File[] files=dir.listFiles();if(files!=null)for(File file:files)file.delete();dir.delete();
        }
    }

    @Test public void unkeyedObservationDoesNotCreatePermanentIdentityOrPin() {
        IdentityRecognition.Sample peer=new IdentityRecognition.Sample("other",RFC,
                "Guest1","guest","localhost","*",now-31L*86400000L);
        assertTrue(IdentityRecognition.keys(peer).isEmpty());
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolveForWrite(
                archive,peer,IdentityArchive.generation(),true,true,"server");
        assertNull(scope);
        assertEquals(0,archive.findConsolidatedIdentity(peer,peer.at));
    }
    @Test public void privateHistoryUsesAccountAnchorAcrossNicknameChangesAndExpiry() {
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","Marylean",now),IdentityArchive.generation());
        assertNotNull(first);
        assertTrue(first.owner.contains("/identity/"));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_away","Marylean",now+1000),IdentityArchive.generation());
        assertEquals(first.owner,second.owner);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope reused=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","someoneElse",now+2000),IdentityArchive.generation());
        assertEquals(first.owner,reused.owner);
        archive.maintain(now+60L*86400000L,true);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope later=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_again","Marylean",now+60L*86400000L+1000),IdentityArchive.generation());
        assertNotEquals(first.owner,later.owner);
    }

    @Test public void differentAccountsAndProviderMatchShareAllStoredOwners() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample a=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","firstIdent","SimosNap-a.example.net","account_a",now);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","secondIdent","SimosNap-b.example.net","account_b",now+1);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,a,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,b,g);
        assertEquals(first.owner,second.owner);
        assertTrue(second.visibleOwners.contains(first.owner));
        assertEquals(second.visibleOwners,PrivateHistoryRouter.resolve(archive,a,g).visibleOwners);
        archive.close();
        assertEquals(second.visibleOwners,PrivateHistoryRouter.storedScope(archive,first.owner,now+2).visibleOwners);
        assertEquals(second.visibleOwners,PrivateHistoryRouter.storedScope(archive,second.owner,now+2).visibleOwners);
        IdentityRecognition.Sample other=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","thirdIdent","SimosNap-c.other.net","account_c",now+3);
        assertNotEquals(first.owner,PrivateHistoryRouter.resolve(archive,other,g).owner);
    }

    @Test public void neutralMessagesAndMoreThanOneBatchOfSessionsRemainVisible() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample a=sample("one",RFC,"Clarice","account_a",now);
        IdentityRecognition.Sample b=sample("one",RFC,"Clarice","account_b",now+1);
        IdentityRecognition.Sample unknown=sample("one",RFC,"Clarice",null,now+2);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,a,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,b,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope neutral=PrivateHistoryRouter.resolve(archive,unknown,g);
        assertNotNull(neutral);assertTrue(neutral.owner.contains("/identity/"));
        assertEquals(first.owner,neutral.owner);assertEquals(second.owner,neutral.owner);
        for(int i=0;i<130;i++){
            IdentityRecognition.Sample peer=sample("one",RFC,"Other"+i,"*",now+3);
            io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolve(archive,peer,g);
            assertEquals(first.owner,scope.owner);
        }
        archive.close();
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
        archive.maintain(later,true);
        archive.close();
        assertNull(PrivateHistoryRouter.storedScope(archive,first.owner,later));
    }

    @Test public void merelyResolvingPrivateScopeDoesNotKeepUnusedAccountForever() {
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","Marylean",now),IdentityArchive.generation());
        assertNotNull(first);
        assertTrue(first.owner.contains("/identity/"));
        long identity=archive.consolidatedIdentityForOwner(first.owner);assertTrue(identity>0);
        long future=now+31L*86400000L;
        archive.maintain(future,true);
        assertFalse(archive.hasConsolidatedIdentity(identity));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope later=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_again","Marylean",future),IdentityArchive.generation());
        assertNotNull(later);
        assertTrue(later.owner.contains("/identity/"));
        assertNotEquals(first.owner,later.owner);
    }

    @Test public void privateHistorySharesAuthenticatedIe2IdentityAndSeparatesUnrelatedInterlocutor() {
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",RFC,"First","firstIdent","host-a","sharedAccount",now);
        IdentityRecognition.Sample next=new IdentityRecognition.Sample("one",RFC,"Second","secondIdent","host-b","sharedAccount",now+1000);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,IdentityArchive.generation());
        io.mrarm.chatlib.android.storage.PrivateHistoryScope b=PrivateHistoryRouter.resolve(archive,next,IdentityArchive.generation());
        assertEquals(a.owner,b.owner);
        assertTrue(b.visibleOwners.contains(a.owner));
        IdentityRecognition.Sample unrelated=new IdentityRecognition.Sample("one",RFC,"First","foreignIdent","foreign.host","otherAccount",now+2000);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope c=PrivateHistoryRouter.resolve(archive,unrelated,IdentityArchive.generation());
        assertNotEquals(a.owner,c.owner);
        assertFalse(c.visibleOwners.contains(a.owner));
    }

    @Test public void largeConsolidatedIdentityKeepsVerifiedPrivateHistoryIsolated() {
        long g=IdentityArchive.generation();
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        for(int i=0;i<80;i++)
            events.add(new IdentityRecognition.Event(sample("one",RFC,"Nick"+i,"verifiedAccount",now+i)));
        // A reused nickname with a different account and technical identity must stay separate.
        IdentityRecognition.Sample foreign=new IdentityRecognition.Sample("one",RFC,"Nick0",
                "foreignIdent","foreign.host","differentAccount",now+100);
        events.add(new IdentityRecognition.Event(foreign));
        assertTrue(archive.recordRecognitionBatch(events,g));

        IdentityRecognition.Sample first=sample("one",RFC,"Nick0","verifiedAccount",now+200);
        long verifiedId=archive.findConsolidatedIdentity(first,first.at);
        long foreignId=archive.findConsolidatedIdentity(foreign,foreign.at);
        assertTrue(verifiedId>0);
        assertTrue(foreignId>0);
        assertNotEquals(archive.canonicalConsolidatedIdentity(verifiedId),
                archive.canonicalConsolidatedIdentity(foreignId));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolve(archive,first,g);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope reused=PrivateHistoryRouter.resolve(archive,foreign,g);
        assertNotNull(scope);
        assertEquals(archive.archiveInstance()+"/identity/"+archive.canonicalConsolidatedIdentity(verifiedId),scope.owner);
        assertNotEquals(scope.owner,reused.owner);
        assertFalse(scope.visibleOwners.contains(reused.owner));
        assertTrue(reused.visibleOwners.contains(reused.owner));
    }

    @Test public void batchedConsolidatedPrivateHistoryHonorsIdentityAndNetworkBoundaries() {
        long generation=IdentityArchive.generation();
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        IdentityRecognition.Sample[] peers=new IdentityRecognition.Sample[140];
        for(int i=0;i<peers.length;i++) {
            peers[i]=sample("one",RFC,"Peer"+i,"*",now);
            events.add(new IdentityRecognition.Event(peers[i]));
        }
        IdentityRecognition.Sample linked=new IdentityRecognition.Sample("one",RFC,"Peer139",
                "distinctIdent","newhost","*",now);
        IdentityRecognition.Sample foreign=sample("one",RFC,"Foreign","otheraccount",now);
        IdentityRecognition.Sample behindForeign=new IdentityRecognition.Sample("one",RFC,"Foreign",
                "distinctIdent","thirdhost","*",now);
        IdentityRecognition.Sample anotherNetwork=sample("two",RFC,"Nick0","*",now);
        events.add(new IdentityRecognition.Event(peers[139],linked,IdentityRecognition.Kind.CHGHOST));
        events.add(new IdentityRecognition.Event(foreign,behindForeign,IdentityRecognition.Kind.CHGHOST));
        events.add(new IdentityRecognition.Event(anotherNetwork));
        assertTrue(archive.recordRecognitionBatch(events,generation));
        long root=archive.findConsolidatedIdentity(peers[0],now);
        long linkedId=archive.findConsolidatedIdentity(linked,now);
        long foreignId=archive.findConsolidatedIdentity(foreign,now);
        long behindId=archive.findConsolidatedIdentity(behindForeign,now);
        long otherNetworkId=archive.findConsolidatedIdentity(anotherNetwork,now);
        assertTrue(root>0&&linkedId>0&&foreignId>0&&behindId>0&&otherNetworkId>0);
        long canonical=archive.canonicalConsolidatedIdentity(root);
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(linkedId));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(foreignId));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(behindId));
        assertNotEquals(canonical,archive.canonicalConsolidatedIdentity(otherNetworkId));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope pvt=PrivateHistoryRouter.resolve(archive,peers[0],generation);
        assertEquals(archive.archiveInstance()+"/identity/"+canonical,pvt.owner);
        assertEquals(pvt.owner,PrivateHistoryRouter.resolve(archive,linked,generation).owner);
        assertEquals(pvt.owner,PrivateHistoryRouter.resolve(archive,foreign,generation).owner);
        assertEquals(pvt.owner,PrivateHistoryRouter.resolve(archive,behindForeign,generation).owner);
        assertNotEquals(pvt.owner,PrivateHistoryRouter.resolve(archive,anotherNetwork,generation).owner);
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

    @Test public void unverifiedPvtLivesOnlyInRamAndMovesOnceAfterIdentityVerification() throws Exception {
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
            assertEquals("pending",storage.getMessages("Peer",20,null,null,null,null).get()
                    .getMessages().get(0).getMessage());
            assertTrue(storage.listPrivateHistories().get().isEmpty());
            data.getIdentityCache().note("Peer","distinctIdent","host","acct");
            io.mrarm.chatlib.android.storage.PrivateHistoryScope verified=router.captureVerifiedPeer("Peer").get();
            assertTrue(verified.owner.contains("/identity/"));
            assertTrue(verified.visibleOwners.stream().anyMatch(owner->owner.startsWith("session/")));
            assertEquals("pending",storage.getMessages("Peer",20,null,null,null,null).get()
                    .getMessages().get(0).getMessage());
            assertEquals(1,storage.listPrivateHistories().get().size());
            data.getIdentityCache().memberLeft("#room","Peer");
            data.getIdentityCache().memberJoined("#room","Peer");
            data.getIdentityCache().note("Peer","other","other.invalid","otherAccount");
            router.captureVerifiedPeer("Peer").get();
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
            assertTrue(resolved.owner.contains("/identity/"));
            assertFalse(resolved.visibleOwners.contains(current));
            assertFalse(resolved.visibleOwners.contains(old));
        } finally {shared.clear();}
    }

    @Test public void uncommittedSessionDoesNotPersistAcrossRenameOrReuse() {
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
            assertFalse(renamed.visibleOwners.contains(owner));
            cache.memberJoined("#room","resilienza");
            assertFalse(router.capture("resilienza",null).get().visibleOwners.contains(owner));
            cache.rename("resilienza_out","resilienza_again");
            router.capturePrivateNickChange("resilienza_out","resilienza_again").run();
            assertFalse(router.capture("resilienza_again",null).get().visibleOwners.contains(owner));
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

    @Test public void deferredNetworkKeepsPvtVolatileThenTransfersItAfterAssociation() throws Exception {
        IdentityArchive shared=IdentityArchive.get(context);shared.clear();
        java.util.concurrent.atomic.AtomicReference<String> network=new java.util.concurrent.atomic.AtomicReference<>("");
        File dir=new File(context.getCacheDir(),"pvt-deferred-network-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdirs());
        io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                new io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi(dir);
        try {
            io.mrarm.chatlib.irc.ServerConnectionData data=new io.mrarm.chatlib.irc.ServerConnectionData();
            PrivateHistoryRouter router=new PrivateHistoryRouter(context,data,network::get,"server");
            storage.setPrivateHistoryRouter(router::capture);
            io.mrarm.chatlib.irc.IrcIdentityCache cache=data.getIdentityCache();
            cache.memberJoined("#room","First");cache.note("First","distinctIdent","host",null);
            storage.addMessage("First",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(),"before",
                    io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            assertEquals(0,shared.findConsolidatedIdentity(new IdentityRecognition.Sample("",RFC,
                    "First","distinctIdent","host",null,now),now));
            cache.rename("First","Second");
            storage.queuePrivateTransition(router.capturePrivateNickChange("First","Second"));
            router.forget("First");
            storage.addMessage("Second",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(),"after-nick",
                    io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            assertEquals(2,storage.getMessages("Second",20,null,null,null,null).get().getMessages().size());
            network.set(IdentityRecognition.network("IRCnet"));
            storage.addMessage("Second",new io.mrarm.chatlib.dto.MessageInfo(null,new java.util.Date(),"after-association",
                    io.mrarm.chatlib.dto.MessageInfo.MessageType.NORMAL),null,null).get();
            assertEquals(3,storage.getMessages("Second",20,null,null,null,null).get().getMessages().size());
            IdentityRecognition.Sample known=new IdentityRecognition.Sample(network.get(),RFC,
                    "Second","distinctIdent","host",null,System.currentTimeMillis());
            assertTrue("Deferred PVT is adopted by the resolved IEv2 owner",shared.findConsolidatedIdentity(known,known.at)>0);
        } finally {
            storage.dispose();File[] files=dir.listFiles();if(files!=null)for(File file:files)file.delete();dir.delete();shared.clear();
        }
    }

    @Test public void temporarySessionOwnersAreNotPartOfPersistentIe2Scope() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=sample("one",RFC,"First","acct",now);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope scope=PrivateHistoryRouter.resolve(archive,first,g);
        String session="session/"+java.util.UUID.randomUUID();
        archive.close();
        assertFalse(PrivateHistoryRouter.resolve(archive,first,g).visibleOwners.contains(session));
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
        long identity=archive.findConsolidatedIdentity(first,now);
        assertTrue(identity>0);
        assertEquals(now/1000L,archive.readConsolidatedIdentity(identity).lastSeen);
        IdentityRecognition.Sample later=sample("one",RFC,"First","acct",now+1000);
        assertNotNull(PrivateHistoryRouter.resolve(archive,later,g,false));
        assertEquals(now/1000L,archive.readConsolidatedIdentity(identity).lastSeen);
        assertNotNull(PrivateHistoryRouter.resolve(archive,later,g,true,false));
        assertEquals(now/1000L,archive.readConsolidatedIdentity(identity).lastSeen);
        assertNotNull(PrivateHistoryRouter.resolve(archive,later,g));
        assertEquals(archive.canonicalConsolidatedIdentity(identity),archive.findConsolidatedIdentity(later,later.at));
        assertEquals((now+1000)/1000L,archive.readConsolidatedIdentity(identity).lastSeen);
        assertTrue(archive.consolidatedValues(identity).stream().anyMatch(value->
                value.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&value.value.equals("acct")
                        &&value.lastSeen==(now+1000)/1000L));
    }

    @Test public void nickTransitionMergesOnlyTheSameTrustedLiveSession() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",RFC,"OldNick",
                "oldIdent","old.host","*",now,"transport:session-1");
        IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",RFC,"NewNick",
                "newIdent","new.host","*",now,"transport:session-1");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                before,after,IdentityRecognition.Kind.NICK_CHANGE)),g));
        long beforeId=archive.findConsolidatedIdentity(before,before.at);
        long afterId=archive.findConsolidatedIdentity(after,after.at);
        assertTrue(beforeId>0&&afterId>0);
        assertEquals(archive.canonicalConsolidatedIdentity(beforeId),archive.canonicalConsolidatedIdentity(afterId));
        assertEquals(PrivateHistoryRouter.resolve(archive,before,g).owner,
                PrivateHistoryRouter.resolve(archive,after,g).owner);

        IdentityRecognition.Sample unrelated=new IdentityRecognition.Sample("one",RFC,"OldNick",
                "otherIdent","other.host","otherAccount",now+2,"transport:session-2");
        archive.recordLiveRecognition(new IdentityRecognition.Event(unrelated),g);
        long unrelatedId=archive.findConsolidatedIdentity(unrelated,unrelated.at);
        assertTrue(unrelatedId>0);
        assertNotEquals(archive.canonicalConsolidatedIdentity(beforeId),
                archive.canonicalConsolidatedIdentity(unrelatedId));
        assertNotEquals(PrivateHistoryRouter.resolve(archive,after,g).owner,
                PrivateHistoryRouter.resolve(archive,unrelated,g).owner);

        IdentityRecognition.Sample wrongSessionBefore=new IdentityRecognition.Sample("one",RFC,"ScopedOld",
                "scopeOldIdent","scope-old.host","*",now+3,"transport:claimed-a");
        IdentityRecognition.Sample wrongSessionAfter=new IdentityRecognition.Sample("one",RFC,"ScopedNew",
                "scopeNewIdent","scope-new.host","*",now+3,"transport:claimed-b");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                wrongSessionBefore,wrongSessionAfter,IdentityRecognition.Kind.NICK_CHANGE)),g));
        long wrongBeforeId=archive.findConsolidatedIdentity(wrongSessionBefore,wrongSessionBefore.at);
        long wrongAfterId=archive.findConsolidatedIdentity(wrongSessionAfter,wrongSessionAfter.at);
        assertTrue(wrongBeforeId>0&&wrongAfterId>0);
        assertNotEquals(archive.canonicalConsolidatedIdentity(wrongBeforeId),
                archive.canonicalConsolidatedIdentity(wrongAfterId));
    }

    @Test public void accountChangeRetainsIdentityAndDoesNotJoinNicknameReuse() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",RFC,"AccountNick",
                "stableIdent","stable.host","oldAccount",now,"transport:account-session");
        IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",RFC,"AccountNick",
                "stableIdent","stable.host","newAccount",now,"transport:account-session");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(
                before,after,IdentityRecognition.Kind.ACCOUNT_CHANGE)),g));
        long beforeId=archive.findConsolidatedIdentity(before,before.at);
        long afterId=archive.findConsolidatedIdentity(after,after.at);
        assertTrue(beforeId>0&&afterId>0);
        assertEquals(archive.canonicalConsolidatedIdentity(beforeId),archive.canonicalConsolidatedIdentity(afterId));
        assertTrue(archive.consolidatedValues(afterId).stream().anyMatch(value->
                value.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&value.value.equals("oldaccount")));
        assertTrue(archive.consolidatedValues(afterId).stream().anyMatch(value->
                value.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&value.value.equals("newaccount")));

        IdentityRecognition.Sample reused=new IdentityRecognition.Sample("one",RFC,"AccountNick",
                "differentIdent","different.host","thirdAccount",now+2,"transport:other-session");
        archive.recordLiveRecognition(new IdentityRecognition.Event(reused),g);
        long reusedId=archive.findConsolidatedIdentity(reused,reused.at);
        assertTrue(reusedId>0);
        assertNotEquals(archive.canonicalConsolidatedIdentity(afterId),
                archive.canonicalConsolidatedIdentity(reusedId));
    }

    @Test public void replayCannotCreateLiveIdentityOwnership() {
        IdentityRecognition.Sample replay=sample("one",RFC,"OldReplay","acct",now);
        assertNull(PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation(),false));
        assertEquals(0,archive.findConsolidatedIdentity(replay,replay.at));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope known=PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation());
        assertNotNull(known);
        assertEquals(known.owner,PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation(),false).owner);
    }

    @Test public void expiredIdentityIsNotKeptAliveByLegacyOwnerReferences() {
        long g=IdentityArchive.generation(),later=now+31L*86400000L;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","guest","SimosNap-a.example.net",null,now);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,g);
        assertTrue(a.owner.contains("/identity/"));
        archive.maintain(later,true);
        IdentityRecognition.Sample second=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,RFC,
                "Clarice","android","SimosNap-b.example.net",null,later);
        assertFalse(PrivateHistoryRouter.resolve(archive,second,g).visibleOwners.contains(a.owner));
        archive.close();
        assertFalse(PrivateHistoryRouter.resolve(archive,second,g).visibleOwners.contains(a.owner));
    }

    @Test public void privateIdentityExpiresWithoutPvtPin() {
        IdentityRecognition.Sample first=sample("one",RFC,"First","*",now);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,IdentityArchive.generation());
        long later=now+31L*86400000L;
        archive.maintain(later,true);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope b=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Second","*",later),IdentityArchive.generation());
        assertFalse(PrivateHistoryRouter.resolve(archive,sample("one",RFC,"Second","*",later),IdentityArchive.generation())
                .visibleOwners.contains(a.owner));
    }
}
