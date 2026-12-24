package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Exercise the real transport without contacting an external IRC server. */
public class IRCConnectionLifecycleTest {
    private static final long WAIT=5;

    private static ServerSocket server() throws IOException {
        ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
        server.setSoTimeout(5000);
        return server;
    }

    private static IRCConnectionRequest request(ServerSocket server){
        return new IRCConnectionRequest().setServerAddress(server.getInetAddress().getHostAddress(),server.getLocalPort())
                .setUser("ident").setRealName("test").addNick("first").addNick("second").addNick("third");
    }

    private static BufferedReader wire(Socket peer) throws IOException {
        peer.setSoTimeout(5000);
        BufferedReader reader=new BufferedReader(new InputStreamReader(peer.getInputStream(),StandardCharsets.UTF_8));
        assertEquals("CAP LS 302",reader.readLine());
        assertEquals("NICK first",reader.readLine());
        assertEquals("USER ident 0 * :test",reader.readLine());
        return reader;
    }

    private static void send(Socket peer,String line) throws IOException {
        peer.getOutputStream().write((line+"\r\n").getBytes(StandardCharsets.UTF_8));
        peer.getOutputStream().flush();
    }

    private static void welcome(Socket peer,String nick) throws IOException {
        send(peer,":irc.test 001 "+nick+" :Welcome");
        send(peer,":irc.test 422 "+nick+" :No MOTD");
    }

    @Test public void preRegistrationFailureAndRegisteredDisconnectAreDistinctAndReusable() throws Exception {
        IRCConnection connection=new IRCConnection();
        AtomicInteger errors=new AtomicInteger(),lost=new AtomicInteger(),ready=new AtomicInteger();
        CountDownLatch failed=new CountDownLatch(1),disconnected=new CountDownLatch(1);
        connection.addDisconnectListener((c,error)->{lost.incrementAndGet();disconnected.countDown();});
        try(ServerSocket server=server()){
            Future<Void> first=connection.connect(request(server),v->ready.incrementAndGet(),error->{errors.incrementAndGet();failed.countDown();});
            try(Socket peer=server.accept()){
                wire(peer);
                connection.disconnect(false);
            }
            try{first.get(WAIT,TimeUnit.SECONDS);fail("Cancelled registration succeeded");}
            catch(ExecutionException expected){}
            assertTrue(failed.await(WAIT,TimeUnit.SECONDS));
            assertEquals(1,errors.get());
            assertEquals(0,lost.get());
            Future<Void> next=connection.connect(request(server),v->ready.incrementAndGet(),error->errors.incrementAndGet());
            try(Socket peer=server.accept()){
                BufferedReader reader=wire(peer);
                send(peer,":irc.test 433 * first :Nickname in use");
                assertEquals("NICK second",reader.readLine());
                send(peer,":irc.test 433 * second :Nickname in use");
                assertEquals("NICK third",reader.readLine());
                welcome(peer,"third");
                next.get(WAIT,TimeUnit.SECONDS);
                Future<Void> ping=connection.sendPing(null,null);
                String command=reader.readLine();
                assertTrue(command.startsWith("PING :"));
                send(peer,":irc.test PONG irc.test :"+command.substring(6));
                ping.get(WAIT,TimeUnit.SECONDS);
            }
            assertTrue(disconnected.await(WAIT,TimeUnit.SECONDS));
            assertEquals(1,ready.get());
            assertEquals(1,errors.get());
            assertEquals(1,lost.get());
        } finally {connection.dispose();}
    }

    @Test public void pendingConnectCanBeCancelledAndDisposedWithoutNullStreamRace() throws Exception {
        IRCConnection connection=new IRCConnection();
        try(ServerSocket server=server()){
            Future<Void> pending=connection.connect(request(server),null,null);
            connection.dispose();
            try{pending.get(WAIT,TimeUnit.SECONDS);fail("Disposed transport registered");}
            catch(ExecutionException expected){}
            Future<Void> rejected=connection.connect(request(server),null,null);
            try{rejected.get(WAIT,TimeUnit.SECONDS);fail("Disposed transport reused");}
            catch(ExecutionException expected){}
        } finally {connection.dispose();}
    }

    @Test public void missedPingClosesOnlyTheTransportThatSentIt() throws Exception {
        IRCConnection connection=new IRCConnection();
        CountDownLatch closed=new CountDownLatch(1);
        connection.addDisconnectListener((c,error)->closed.countDown());
        try(ServerSocket server=server()){
            Future<Void> connected=connection.connect(request(server),null,null);
            try(Socket peer=server.accept()){
                BufferedReader reader=wire(peer);
                welcome(peer,"first");
                connected.get(WAIT,TimeUnit.SECONDS);
                Future<Void> ping=connection.sendPing(null,null);
                assertTrue(reader.readLine().startsWith("PING :"));
                // Queue a write barrier, ensuring PING was actually written.
                connection.sendCommandRaw("NOTICE first :barrier",null,null).get(WAIT,TimeUnit.SECONDS);
                assertEquals("NOTICE first :barrier",reader.readLine());
                connection.expirePing(ping,0);
                assertTrue(closed.await(WAIT,TimeUnit.SECONDS));
                try{ping.get(WAIT,TimeUnit.SECONDS);fail("Unanswered PING succeeded");}
                catch(ExecutionException expected){}
                Future<Void> next=connection.connect(request(server),null,null);
                try(Socket second=server.accept()){
                    BufferedReader wire=wire(second);
                    welcome(second,"first");
                    next.get(WAIT,TimeUnit.SECONDS);
                    connection.expirePing(ping,0);
                    connection.sendCommandRaw("NOTICE first :still connected",null,null).get(WAIT,TimeUnit.SECONDS);
                    assertEquals("NOTICE first :still connected",wire.readLine());
                }
            }
        }finally{connection.dispose();}
    }
}
