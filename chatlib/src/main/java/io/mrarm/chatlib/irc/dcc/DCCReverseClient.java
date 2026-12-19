package io.mrarm.chatlib.irc.dcc;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

public class DCCReverseClient implements Closeable {

    private FileChannel file;
    private ServerSocketChannel serverSocket;
    private SelectionKey serverKey;
    private volatile DCCClient client;
    private boolean closed;
    private long offset;
    private long size;
    private StateListener stateListener;

    public DCCReverseClient(FileChannel file, long offset, long size) {
        this.file = file;
        this.offset = offset;
        this.size = size;
    }

    public synchronized void setStateListener(StateListener stateListener) {
        this.stateListener = stateListener;
    }

    public synchronized int createServerSocket() throws IOException {
        if (closed) throw new java.nio.channels.ClosedChannelException();
        if (serverSocket == null) {
            serverSocket = ServerSocketChannel.open();
            serverSocket.socket().bind(new InetSocketAddress(0));
            serverSocket.configureBlocking(false);
            serverKey = DCCIOHandler.getInstance().register(serverSocket, SelectionKey.OP_ACCEPT, (SelectionKey k) -> {
                if (k.isAcceptable())
                    doAccept();
            });
        }
        return serverSocket.socket().getLocalPort();
    }

    public synchronized int getPort() {
        if (serverSocket == null)
            return -1;
        return serverSocket.socket().getLocalPort();
    }

    public DCCClient getClient() {
        return client;
    }

    @Override
    public void close() {
        ServerSocketChannel listener;
        FileChannel destination;
        DCCClient active;
        StateListener callback;
        synchronized (this) {
            if (closed) return;
            closed = true;
            listener = serverSocket;
            serverSocket = null;
            if (serverKey != null) DCCIOHandler.getInstance().unregister(serverKey);
            serverKey = null;
            destination = file;
            file = null;
            active = client;
            callback = stateListener;
        }
        try {
            if (listener != null) listener.close();
        } catch (IOException ignored) { }
        try {
            if (destination != null) destination.close();
        } catch (IOException ignored) { }
        if (active != null) active.close();
        if (callback != null) callback.onClosed(this);
    }

    private void doAccept() throws IOException {
        DCCClient accepted;
        StateListener callback;
        try {
            synchronized (this) {
                if (closed || serverSocket == null) return;
                SocketChannel socket = serverSocket.accept();
                if (socket == null) return;
                accepted = new DCCClient(file, offset, size);
                client = accepted;
                file = null; // ownership transferred even if start fails
                accepted.setCloseListener(ignored -> close());
                try {
                    accepted.start(socket);
                } catch (IOException | RuntimeException failure) {
                    try { socket.close(); } catch (IOException ignored) { }
                    throw failure;
                }
                if (serverKey != null) DCCIOHandler.getInstance().unregister(serverKey);
                serverKey = null;
                serverSocket.close();
                serverSocket = null;
                callback = stateListener;
            }
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
        if (callback != null) callback.onClientConnected(this, accepted);
    }

    public interface StateListener {

        void onClosed(DCCReverseClient reverseClient);

        void onClientConnected(DCCReverseClient reverseClient, DCCClient client);

    }

}
