package io.mrarm.irc.identity;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.IRCConnectionRequest;
import io.mrarm.chatlib.irc.PassiveIdentityObserver;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.irc.WhoXAccountHandler;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** End-to-end identity protocol test over the same loopback IRC transport used by chatlib tests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class Iev2IrcLoopbackIntegrationTest {
    private static final long WAIT_SECONDS=5;
    private Context context;
    private IdentityArchive archive;
    private final ArrayDeque<Runnable> writes=new ArrayDeque<>();
    private final java.util.Map<String,CountDownLatch> transitions=new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String,CountDownLatch> observedWhox=new java.util.concurrent.ConcurrentHashMap<>();
    private final List<Peer> peers=new java.util.ArrayList<>();
    private final List<SQLiteMessageStorageApi> stores=new java.util.ArrayList<>();
    private final List<File> dirs=new java.util.ArrayList<>();

    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        archive=IdentityArchive.get(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);
        IdentityArchiveSettings.setRetentionDays(context,30);
        IdentityArchiveSettings.setExpiryDays(context,365);
    }

    @After public void cleanup() {
        for(Peer peer:peers)peer.close();
        peers.clear();
        for(SQLiteMessageStorageApi store:stores)store.dispose();
        stores.clear();
        for(File dir:dirs) {
            File[] files=dir.listFiles();
            if(files!=null)for(File file:files)file.delete();
            dir.delete();
        }
        dirs.clear();
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED)
                .remove(IdentityArchiveSettings.RETENTION)
                .remove(IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }

    @Test public void accountNotifyWhoxTransitionsPvtAndConcurrentNetworkIsolation() throws Exception {
        Peer first=connectedPeer("bot1",true,true,"LoopNet");
        Peer second=connectedPeer("bot2",true,true,"loopnet");
        Peer third=connectedPeer("bot3",true,true,"OtherNet");
        List<Peer> active=Arrays.asList(first,second,third);

        // All three real transports negotiate account-notify independently and stay live together.
        for(Peer peer:active)assertTrue(peer.connection.getServerConnectionData()
                .getCapabilityManager().isEnabled("account-notify"));

        WhoRequest[] requests=new WhoRequest[3];
        String[] nicks={"SharedNick","SharedNick","SharedNick"};
        String[] accounts={"shared-account","shared-account","shared-account"};
        String[] idents={"shared-ident","shared-ident","shared-ident"};
        for(int i=0;i<active.size();i++)requests[i]=active.get(i).beginWho("#identity",nicks[i],accounts[i]);

        // Requests are issued concurrently. A forged token and wrong 315 channel cannot complete peer one.
        for(int i=0;i<active.size();i++)assertEquals(WhoXAccountHandler.query("#identity",requests[i].token),
                active.get(i).readLine());
        first.send(":irc.test 354 bot1 999 ident-foreign host-foreign WrongNick H wrong-account :Foreign");
        first.send(":irc.test 315 bot1 #other :Not this WHO");
        first.pingBarrier("wrong-whox-barrier");
        assertEquals(1,requests[0].done.getCount());
        assertNull(first.data.getIdentityCache().get("WrongNick"));

        // Responses are deliberately delivered in reverse connection order; tokens are scoped per handler.
        for(int i=active.size()-1;i>=0;i--) {
            Peer peer=active.get(i);
            String bot="bot"+(i+1);
            peer.send(":irc.test 354 "+bot+" "+requests[i].token+" "+idents[i]+" shared.host "+nicks[i]
                    +" H "+accounts[i]+" :Person");
            peer.send(":irc.test 315 "+bot+" #identity :End of WHO");
        }
        for(int i=0;i<active.size();i++) {
            assertTrue(requests[i].done.await(WAIT_SECONDS,TimeUnit.SECONDS));
            assertTrue(requests[i].observed.await(WAIT_SECONDS,TimeUnit.SECONDS));
        }
        flushIdentityWrites();
        long[] identityIds=new long[3];
        for(int i=0;i<active.size();i++) {
            Peer peer=active.get(i);
            String net=IdentityRecognition.network(peer.network);
            IdentityRecognition.Sample sample=new IdentityRecognition.Sample(net,IRCCaseMapping.RFC1459,
                    nicks[i],idents[i],"shared.host",accounts[i],System.currentTimeMillis());
            identityIds[i]=archive.findConsolidatedIdentity(sample,sample.at);
            assertTrue("WHOX must persist identity for connection "+i,identityIds[i]>0);
            assertTrue(peer.connection.getServerConnectionData().getSupportList().isWhoxSupported());
            assertEquals(peer.network,peer.connection.getServerConnectionData().getSupportList().getNetwork());
        }
        assertEquals("different endpoints declaring the same NETWORK share the namespace",
                archive.canonicalConsolidatedIdentity(identityIds[0]),
                archive.canonicalConsolidatedIdentity(identityIds[1]));
        assertNotEquals(archive.canonicalConsolidatedIdentity(identityIds[1]),
                archive.canonicalConsolidatedIdentity(identityIds[2]));
        assertNotEquals(archive.canonicalConsolidatedIdentity(identityIds[0]),
                archive.canonicalConsolidatedIdentity(identityIds[2]));

        // Store real incoming PVT through SQLite and the production IEv2 router.
        Peer ownerPeer=first;
        String originalOwner=attachPvtAndReceive(ownerPeer,"SharedNick","before-transition");
        CountDownLatch accountChanged=new CountDownLatch(1);
        transitions.put("ACCOUNT_CHANGE:SharedNick:acct-renamed",accountChanged);
        ownerPeer.send(":SharedNick!shared-ident@shared.host ACCOUNT acct-renamed");
        ownerPeer.pingBarrier("account-change-barrier");
        assertTrue("ACCOUNT notification must reach the production collector",
                accountChanged.await(WAIT_SECONDS,TimeUnit.SECONDS));
        flushIdentityWrites();
        IdentityRecognition.Sample renamedAccount=new IdentityRecognition.Sample(
                IdentityRecognition.network(ownerPeer.network),IRCCaseMapping.RFC1459,
                "SharedNick","shared-ident","shared.host","acct-renamed",System.currentTimeMillis());
        long afterAccount=archive.findConsolidatedIdentity(renamedAccount,renamedAccount.at);
        assertEquals(archive.canonicalConsolidatedIdentity(identityIds[0]),
                archive.canonicalConsolidatedIdentity(afterAccount));

        CountDownLatch nickChanged=new CountDownLatch(1);
        transitions.put("NICK_CHANGE:NewNick",nickChanged);
        ownerPeer.send(":SharedNick!shared-ident@shared.host NICK :NewNick");
        ownerPeer.pingBarrier("nick-change-barrier");
        assertTrue(nickChanged.await(WAIT_SECONDS,TimeUnit.SECONDS));
        ownerPeer.store.addMessage("NewNick",message("after-transition"),null,null).get(WAIT_SECONDS,TimeUnit.SECONDS);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope newScope=ownerPeer.router.captureVerifiedPeer("NewNick")
                .get();
        assertEquals(originalOwner,newScope.owner);
        List<MessageInfo> sameOwner=ownerPeer.store.getMessages("NewNick",20,null,null,null,null)
                .get(WAIT_SECONDS,TimeUnit.SECONDS).getMessages();
        assertEquals(2,sameOwner.size());

        // Reusing the old nickname with different live mask/account creates a different owner and no history leak.
        ownerPeer.send(":SharedNick!new-ident@new.host JOIN #room acct-reuse :Different Person");
        ownerPeer.pingBarrier("reuse-join-barrier");
        ownerPeer.send(":SharedNick!new-ident@new.host PRIVMSG bot1 :reused-nick-message");
        ownerPeer.pingBarrier("reuse-message-barrier");
        io.mrarm.chatlib.android.storage.PrivateHistoryScope reused=ownerPeer.router.captureVerifiedPeer("SharedNick")
                .get();
        assertNotEquals(originalOwner,reused.owner);
        List<MessageInfo> reusedHistory=ownerPeer.store.getMessages("SharedNick",20,null,null,null,null)
                .get(WAIT_SECONDS,TimeUnit.SECONDS).getMessages();
        assertEquals(1,reusedHistory.size());
        assertEquals("reused-nick-message",reusedHistory.get(0).getMessage());

        // A server with neither capability nor WHOX support remains usable and does not invent account evidence.
        Peer limited=connectedPeer("limited",false,false,null);
        assertFalse(limited.connection.getServerConnectionData().getCapabilityManager().isEnabled("account-notify"));
        assertFalse(limited.connection.getServerConnectionData().getSupportList().isWhoxSupported());
        limited.send(":Limited!limited-ident@limited.host ACCOUNT claimed-account");
        limited.send(":Limited!limited-ident@limited.host JOIN #unscoped");
        limited.pingBarrier("unsupported-account-barrier");
        io.mrarm.chatlib.irc.IrcIdentityCache.Identity unsupported=limited.data.getIdentityCache().get("Limited");
        assertTrue(unsupported==null||!unsupported.accountKnown||unsupported.account==null);
        flushIdentityWrites();
        assertTrue("a server without NETWORK must not write under an endpoint fallback",
                archive.searchConsolidated(null,IdentityArchive.SearchField.ALL,"Limited",false,0,20)
                        .identities.isEmpty());
    }

    private Peer connectedPeer(String bot,boolean accountNotify,boolean whox) throws Exception {
        return connectedPeer(bot,accountNotify,whox,"Integration-"+bot);
    }

    private Peer connectedPeer(String bot,boolean accountNotify,boolean whox,String network) throws Exception {
        Peer peer=new Peer(bot,accountNotify,whox,network);
        peers.add(peer);
        return peer;
    }

    private final class Peer {
        final ServerSocket server;
        final Socket socket;
        final BufferedReader reader;
        final IRCConnection connection=new IRCConnection();
        final ServerConnectionData data=connection.getServerConnectionData();
        final WhoXAccountHandler who=new WhoXAccountHandler();
        final String bot;
        final String network;
        final SQLiteMessageStorageApi store;
        final PrivateHistoryRouter router;
        Future<Void> connected;

        Peer(String bot,boolean accountNotify,boolean whox,String network) throws Exception {
            this.bot=bot;
            this.network=network;
            server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
            server.setSoTimeout(5000);
            File dir=new File(context.getCacheDir(),"irc-e2e-"+java.util.UUID.randomUUID());
            assertTrue(dir.mkdirs());
            dirs.add(dir);
            store=new SQLiteMessageStorageApi(dir);
            stores.add(store);
            java.util.function.Supplier<String> logicalNetwork=()-> {
                String advertised=data.getSupportList().getNetwork();
                return advertised==null?"":IdentityRecognition.network(advertised);
            };
            router=new PrivateHistoryRouter(context,data,logicalNetwork,"integration-"+bot);
            store.setPrivateHistoryRouter(router::capture);
            data.setMessageStorageApi(store);
            data.setPrivateNickChangeListener((oldNick,newNick)->{
                Runnable transition=router.capturePrivateNickChange(oldNick,newNick);
                if(transition!=null)store.queuePrivateTransition(transition);
            });
            IdentityCollector.Writer writer=new IdentityCollector.Writer(context,(job,delay)->{
                synchronized(writes){writes.addLast(job);writes.notifyAll();}
            },(events,g)->archive.recordRecognitionBatch(events,g));
            IdentityCollector collector=new IdentityCollector(context,logicalNetwork,writer,data.getIdentityCache());
            data.setPassiveIdentityObserver(new PassiveIdentityObserver() {
                @Override public boolean enabled(){return collector.enabled();}
                @Override public void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                        String newNick,String newIdent,String newHost,String newAccount,String transition,long at) {
                    observe(mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,transition,at,null);
                }
                @Override public void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                        String newNick,String newIdent,String newHost,String newAccount,String transition,long at,String realname) {
                    collector.observe(mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,transition,at,realname);
                    if("ACCOUNT_CHANGE".equals(transition)) {
                        CountDownLatch latch=transitions.get("ACCOUNT_CHANGE:"+nick+":"+newAccount);
                        if(latch!=null)latch.countDown();
                    }
                    if("NICK_CHANGE".equals(transition)) {
                        CountDownLatch latch=transitions.get("NICK_CHANGE:"+newNick);
                        if(latch!=null)latch.countDown();
                    }
                }
            });
            connected=connection.connect(new IRCConnectionRequest().setServerAddress("127.0.0.1",server.getLocalPort())
                    .setUser("ident").setRealName("loopback").addNick(bot),null,null);
            socket=server.accept();
            socket.setSoTimeout(5000);
            reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8));
            assertEquals("CAP LS 302",reader.readLine());
            assertEquals("NICK "+bot,reader.readLine());
            assertEquals("USER ident 0 * :loopback",reader.readLine());
            send(":irc.test CAP * LS :"+(accountNotify?"account-notify":"sasl"));
            if(accountNotify)assertEquals("CAP REQ :account-notify",reader.readLine());
            else assertEquals("CAP END",reader.readLine());
            if(accountNotify) {
                send(":irc.test CAP "+bot+" ACK :account-notify");
                assertEquals("CAP END",reader.readLine());
            }
            send(":irc.test 005 "+bot+(network==null?"":" NETWORK="+network)+(whox?" WHOX":"")+" :are supported by this server");
            send(":irc.test 001 "+bot+" :Welcome");
            send(":irc.test 422 "+bot+" :No MOTD");
            connected.get(WAIT_SECONDS,TimeUnit.SECONDS);
            data.getCommandHandlerList().registerHandler(who);
        }

        WhoRequest beginWho(String channel,String nick,String account) throws Exception {
            CountDownLatch done=new CountDownLatch(1);
            CountDownLatch observed=new CountDownLatch(1);
            String token=who.begin(channel,done::countDown,(observedNick,observedAccount)->{
                if(nick.equals(observedNick)&&account.equals(observedAccount))observed.countDown();
            });
            data.getApi().sendCommand("WHO",false,channel,"%tuhnfar,"+token);
            return new WhoRequest(token,done,observed);
        }

        String readLine() throws Exception {return reader.readLine();}
        void send(String line) throws Exception {
            socket.getOutputStream().write((line+"\r\n").getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
        }
        void pingBarrier(String value) throws Exception {
            send(":irc.test PING :"+value);
            assertEquals("PONG :"+value,reader.readLine());
        }
        void close() {
            try{connection.dispose();}catch(RuntimeException ignored){}
            try{socket.close();}catch(Exception ignored){}
            try{server.close();}catch(Exception ignored){}
        }
    }

    private String attachPvtAndReceive(Peer peer,String nick,String text) throws Exception {
        io.mrarm.chatlib.android.storage.PrivateHistoryScope initial=peer.router.captureVerifiedPeer(nick)
                .get();
        peer.send(":"+nick+"!shared-ident@shared.host PRIVMSG "+peer.bot+" :"+text);
        peer.pingBarrier("pvt-store-barrier");
        List<MessageInfo> stored=peer.store.getMessages(nick,10,null,null,null,null)
                .get(WAIT_SECONDS,TimeUnit.SECONDS).getMessages();
        assertEquals(1,stored.size());
        assertEquals(text,stored.get(0).getMessage());
        return initial.owner;
    }

    private MessageInfo message(String value) {
        return new MessageInfo(null,new java.util.Date(),value,MessageInfo.MessageType.NORMAL);
    }

    private void flushIdentityWrites() {
        while(true) {
            Runnable job;
            synchronized(writes){job=writes.pollFirst();}
            if(job==null)return;
            job.run();
        }
    }

    private static final class WhoRequest {
        final String token;
        final CountDownLatch done;
        final CountDownLatch observed;
        WhoRequest(String token,CountDownLatch done,CountDownLatch observed){
            this.token=token;this.done=done;this.observed=observed;
        }
    }
}
