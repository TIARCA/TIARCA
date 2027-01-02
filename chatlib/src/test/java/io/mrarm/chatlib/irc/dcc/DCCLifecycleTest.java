package io.mrarm.chatlib.irc.dcc;

import org.junit.Test;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class DCCLifecycleTest {
    @Test public void unmatchedAndRepeatedClosuresDoNotRemoveOtherTransfers() {
        Object a = new Object(), b = new Object(), unknown = new Object();
        ArrayList<Object> transfers = new ArrayList<>(Arrays.asList(a, b));
        assertNull(DCCUtils.removeMatching(transfers, x -> x == unknown));
        assertEquals(Arrays.asList(a, b), transfers);
        assertSame(b, DCCUtils.removeMatching(transfers, x -> x == b));
        assertNull(DCCUtils.removeMatching(transfers, x -> x == b));
        assertEquals(Arrays.asList(a), transfers);
    }

    @Test public void progressSupportsUnknownSizesAndLongValues() {
        assertEquals(-1, DCCUtils.progress(0, 0));
        assertEquals(-1, DCCUtils.progress(10, -1));
        assertEquals(0, DCCUtils.progress(-1, 100));
        assertEquals(50000, DCCUtils.progress(Long.MAX_VALUE / 2, Long.MAX_VALUE));
        assertEquals(100000, DCCUtils.progress(Long.MAX_VALUE, Long.MAX_VALUE - 1));
    }

    @Test public void directCloseNotifiesExactlyOnceAndCannotRestart() throws Exception {
        Path path = Files.createTempFile("dcc-direct-", ".bin");
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            DCCClient client = new DCCClient(file.getChannel(), 0, 0);
            AtomicInteger calls = new AtomicInteger();
            client.setCloseListener(value -> calls.incrementAndGet());
            client.close();
            client.close();
            assertEquals(1, calls.get());
            assertFalse(file.getChannel().isOpen());
            try (java.nio.channels.SocketChannel socket = java.nio.channels.SocketChannel.open()) {
                try {
                    client.start(socket);
                    fail("Closed client restarted");
                } catch (java.nio.channels.ClosedChannelException expected) {
                    assertFalse(socket.isOpen());
                }
            }
        } finally { Files.deleteIfExists(path); }
    }

    @Test public void reverseCloseNotifiesExactlyOnceAndCannotRestart() throws Exception {
        Path path = Files.createTempFile("dcc-reverse-", ".bin");
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            DCCReverseClient reverse = new DCCReverseClient(file.getChannel(), 0, 0);
            AtomicInteger calls = new AtomicInteger();
            reverse.setStateListener(new DCCReverseClient.StateListener() {
                @Override public void onClosed(DCCReverseClient value) { calls.incrementAndGet(); }
                @Override public void onClientConnected(DCCReverseClient value, DCCClient client) { }
            });
            reverse.close();
            reverse.close();
            assertEquals(1, calls.get());
            assertFalse(file.getChannel().isOpen());
            try {
                reverse.createServerSocket();
                fail("Closed reverse listener restarted");
            } catch (java.nio.channels.ClosedChannelException expected) { }
        } finally { Files.deleteIfExists(path); }
    }

    @Test(timeout = 10000) public void directAndReversePersistDataAndCloseOnce() throws Exception {
        for (boolean reverse : new boolean[]{false, true}) {
            Path path = Files.createTempFile("dcc-loopback-", ".bin");
            byte[] data = new byte[8193];
            new java.util.Random(10).nextBytes(data);
            java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
            AtomicInteger calls = new AtomicInteger();
            try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
                if (reverse) {
                    try (DCCReverseClient client = new DCCReverseClient(file.getChannel(), 0, 0)) {
                        client.setStateListener(new DCCReverseClient.StateListener() {
                            @Override public void onClosed(DCCReverseClient value) {
                                calls.incrementAndGet(); closed.countDown();
                            }
                            @Override public void onClientConnected(DCCReverseClient value, DCCClient direct) { }
                        });
                        int port = client.createServerSocket();
                        try (java.net.Socket peer = new java.net.Socket("127.0.0.1", port)) {
                            peer.getOutputStream().write(data);
                            peer.shutdownOutput();
                            assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS));
                        }
                        client.close();
                    }
                } else {
                    try (java.net.ServerSocket listener = new java.net.ServerSocket(0);
                         DCCClient client = new DCCClient(file.getChannel(), 0, 0);
                         java.nio.channels.SocketChannel socket = java.nio.channels.SocketChannel.open(
                                 new java.net.InetSocketAddress("127.0.0.1", listener.getLocalPort()));
                         java.net.Socket peer = listener.accept()) {
                        client.setCloseListener(value -> { calls.incrementAndGet(); closed.countDown(); });
                        client.start(socket);
                        peer.getOutputStream().write(data);
                        peer.shutdownOutput();
                        assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS));
                        client.close();
                    }
                }
                assertEquals(1, calls.get());
                assertArrayEquals(data, Files.readAllBytes(path));
            } finally { Files.deleteIfExists(path); }
        }
    }

    @Test(timeout = 10000) public void uploadClosesOnceAfterFinalAcknowledgement() throws Exception {
        Path path = Files.createTempFile("dcc-upload-", ".bin");
        byte[] data = new byte[8193];
        new java.util.Random(11).nextBytes(data);
        Files.write(path, data);
        java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger created = new AtomicInteger(), destroyed = new AtomicInteger();
        try (DCCServer server = new DCCServer(
                () -> java.nio.channels.FileChannel.open(path, java.nio.file.StandardOpenOption.READ), 1)) {
            server.addSessionListener(new DCCServer.SessionListener() {
                @Override public void onSessionCreated(DCCServer s, DCCServer.UploadSession session) {
                    created.incrementAndGet();
                }
                @Override public void onSessionDestroyed(DCCServer s, DCCServer.UploadSession session) {
                    destroyed.incrementAndGet(); closed.countDown();
                }
            });
            int port = server.createServerSocket();
            try (java.net.Socket peer = new java.net.Socket("127.0.0.1", port)) {
                peer.setSoTimeout(3000);
                byte[] received = new byte[data.length];
                new java.io.DataInputStream(peer.getInputStream()).readFully(received);
                assertArrayEquals(data, received);
                java.io.DataOutputStream acknowledgement = new java.io.DataOutputStream(peer.getOutputStream());
                acknowledgement.writeInt(received.length);
                acknowledgement.flush();
                assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS));
                server.close();
                assertEquals(1, created.get());
                assertEquals(1, destroyed.get());
            }
        } finally { Files.deleteIfExists(path); }
    }
}
