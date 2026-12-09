package io.mrarm.chatlib.irc;

import io.mrarm.chatlib.ChatApiException;
import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.dto.WhoisInfo;
import io.mrarm.chatlib.irc.handlers.MessageCommandHandler;
import io.mrarm.chatlib.irc.handlers.NickCommandHandler;
import io.mrarm.chatlib.irc.handlers.PongCommandHandler;
import io.mrarm.chatlib.irc.handlers.WhoisCommandHandler;
import io.mrarm.chatlib.message.SimpleMessageStorageApi;
import io.mrarm.chatlib.user.SimpleUserInfoApi;
import io.mrarm.chatlib.util.SettableFuture;
import io.mrarm.chatlib.util.SimpleRequestExecutor;

import javax.net.ssl.*;
import java.io.IOException;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Future;

public class IRCConnection extends ServerConnectionApi {

    private static final MessageCommandHandler selfMessageHandler = new MessageCommandHandler();

    private static final String[] AUTH_COMMAND_PREFIXES = new String[] { "PASS ", "OPER", "PRIVMSG NickServ :IDENTIFY ",
            "NICKSERV IDENTIFY " };

    private Charset charset;
    private Socket socket;
    private InputStream socketInputStream;
    private OutputStream socketOutputStream;
    private MessageHandler inputHandler;
    private ResponseCallback<Void> connectCallback;
    private ResponseErrorCallback connectErrorCallback;
    private final List<DisconnectListener> disconnectListeners = new ArrayList<>();

    private SimpleRequestExecutor executor = new SimpleRequestExecutor();

    public IRCConnection() {
        super(new ServerConnectionData());
        inputHandler = new MessageHandler(getServerConnectionData());
        getServerConnectionData().setUserInfoApi(new SimpleUserInfoApi());
        getServerConnectionData().setMessageStorageApi(new SimpleMessageStorageApi());
    }

    private void sendCommandRaw(String string, boolean flush) throws IOException {
        synchronized (socketOutputStream) {
            byte[] data = (string + "\r\n").getBytes(charset);
            if (data.length > 512)
                throw new IOException("Too long message");
            socketOutputStream.write(data);
            String printStr = string;
            for (String s : AUTH_COMMAND_PREFIXES) {
                if (string.regionMatches(true, 0, s, 0, s.length())) {
                    printStr = s + "***";
                    break;
                }
            }
            System.out.println("Sent: " + printStr);
            if (flush)
                socketOutputStream.flush();
        }
    }

    private void sendCommand(boolean flush, String command, boolean isLastArgFullLine, String... args) throws IOException {
        sendCommandRaw(formatCommand(command, isLastArgFullLine, args), flush);
    }

    static String formatCommand(String command, boolean isLastArgFullLine, String... args) {
        StringBuilder builder = new StringBuilder();
        builder.append(command); // TODO: validate
        builder.append(' ');
        int l = args != null ? args.length : 0;
        for (int i = 0; i < l; i++) {
            if (i > 0)
                builder.append(' ');
            if (i == l - 1 && isLastArgFullLine) {
                builder.append(':');
                // TODO: validate
            } else {
                // TODO: validate
            }
            builder.append(args[i]);
        }
        return builder.toString();
    }

    @Override
    public void sendCommand(String command, boolean isLastArgFullLine, String... args) throws IOException {
        sendCommand(true, command, isLastArgFullLine, args);
    }

    private String readCommand() throws IOException {
        // IRCv3 permits up to 8191 tag bytes in addition to the ordinary IRC line.
        byte[] buf = new byte[8191 + 512];
        while (true) {
            int length = 0;
            boolean overflow = false;
            int v;
            while ((v = socketInputStream.read()) != -1 && v != '\n' && v != '\r') {
                if (length < buf.length)
                    buf[length++] = (byte) v;
                else
                    overflow = true;
            }
            if (v == -1)
                throw new EOFException("IRC transport reached end of stream");
            // Drain an oversized line completely, never interpret its tail as a new command.
            if (overflow || length == 0)
                continue;
            if (buf[0] == '@') {
                int separator = 1;
                while (separator < length && buf[separator] != ' ')
                    separator++;
                if (separator == length || separator + 1 > 8191 || length - separator - 1 > 510)
                    continue;
                return new String(buf, 0, separator + 1, StandardCharsets.UTF_8)
                        + new String(buf, separator + 1, length - separator - 1, charset);
            }
            return new String(buf, 0, length, charset);
        }
    }

    private void handleInput() {
        System.out.println("IRC transport: reader started; thread=" +
                Thread.currentThread().getName());
        try {
            while (true) {
                String command = readCommand();
                System.out.println("Got: " + command);
                try {
                    inputHandler.handleLine(command);
                } catch (InvalidMessageException e) {
                    getServerConnectionData().getServerStatusData().addMessage(new StatusMessageInfo(
                            null, new Date(), StatusMessageInfo.MessageType.UNHANDLED_MESSAGE, command));
                }
            }
        } catch (IOException e) {
            Socket currentSocket = socket;
            System.err.println("IRC transport: reader stopped; error=" +
                    e.getClass().getSimpleName() + ", message=" + e.getMessage() +
                    ", socketPresent=" + (currentSocket != null) + ", socketClosed=" +
                    (currentSocket != null && currentSocket.isClosed()) + ", thread=" +
                    Thread.currentThread().getName());
            e.printStackTrace();
            socketInputStream = null;
            synchronized (socketOutputStream) {
                socketOutputStream = null;
            }
            getServerConnectionData().getOutgoingMessages().disconnected();
            getServerConnectionData().addLocalMessageToAllChannels(new MessageInfo(null, new Date(), null, MessageInfo.MessageType.DISCONNECT_WARNING));
            getServerConnectionData().getServerStatusData().addMessage(new StatusMessageInfo(null, new Date(), StatusMessageInfo.MessageType.DISCONNECT_WARNING, null));
            getServerConnectionData().getCommandHandlerList().notifyDisconnected();
            synchronized (this) {
                socket = null;
                if (connectErrorCallback != null)
                    connectErrorCallback.onError(e);
            }
            synchronized (disconnectListeners) {
                for (DisconnectListener listener : disconnectListeners) {
                    listener.onDisconnected(this, e);
                }
            }
        }
    }

    public Future<Void> connect(IRCConnectionRequest request, ResponseCallback<Void> callback,
                                ResponseErrorCallback errorCallback) {
        SettableFuture<Void> f = new SettableFuture<>();
        executor.queue(() -> {
            try {
                synchronized (this) {
                    if (socket != null)
                        throw new RuntimeException("Already connected");
                    connectCallback = (Void v) -> {
                        f.set(v);
                        callback.onResponse(v);
                    };
                    connectErrorCallback = (Exception e) -> {
                        f.setExecutionException(e);
                        errorCallback.onError(e);
                    };
                    connectSync(request);
                }
            } catch (Exception exception) {
                errorCallback.onError(exception);
                f.setExecutionException(exception);
            }
        });
        return f;
    }

    public void disconnect(boolean cleanly) {
        if (socket != null) {
            if (cleanly) {
                try {
                    if (socketInputStream != null)
                        socketInputStream.close();
                    if (socketOutputStream != null)
                        socketOutputStream.close();
                } catch (IOException ignored) {
                }
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    public Future<Void> disconnect(ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            disconnect(true);
            return null;
        }, callback, errorCallback);
    }

    public void addDisconnectListener(DisconnectListener listener) {
        synchronized (disconnectListeners) {
            disconnectListeners.add(listener);
        }
    }

    public void removeDisconnectListener(DisconnectListener listener) {
        synchronized (disconnectListeners) {
            disconnectListeners.remove(listener);
        }
    }

    // TODO: validate params

    @Override
    public Future<Void> quit(String message, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            sendCommand("QUIT", true, message);
            disconnect(true);
            return null;
        }, callback, errorCallback);
    }

    public Future<Void> sendPing(ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        final String pingId = UUID.randomUUID().toString();
        SettableFuture<Void> ret = new SettableFuture<>();
        executor.queue(ret, () -> {
            if (getServerConnectionData().getCommandHandlerList().getHandler(PongCommandHandler.class).onRequested(
                    pingId, (Void v) -> {
                        executor.queue(() -> {
                            ret.set(v);
                            if (callback != null)
                                callback.onResponse(v);
                        });
                    }, (String s, int i, String e) -> {
                        NumericReplyException exception = new NumericReplyException(i, e);
                        if (errorCallback != null)
                            errorCallback.onError(exception);
                        ret.setExecutionException(exception);
                    }))
                sendCommand("PING", true, pingId);
        }, errorCallback);
        return ret;
    }

    @Override
    public Future<WhoisInfo> sendWhois(String nick, ResponseCallback<WhoisInfo> callback, ResponseErrorCallback errorCallback) {
        SettableFuture<WhoisInfo> ret = new SettableFuture<>();
        executor.queue(ret, () -> {
            // Before numeric 001, a server may reject WHOIS without completing the
            // normal 311/318 reply. Let the UI offer an immediate retry instead.
            if (getServerConnectionData().getRegistrationTimeMillis() == 0L)
                throw new ChatApiException("WHOIS unavailable before server registration");
            if (getServerConnectionData().getCommandHandlerList().getHandler(WhoisCommandHandler.class).onRequested(
                    nick, (WhoisInfo info) -> {
                        executor.queue(() -> {
                            ret.set(info);
                            if (callback != null)
                                callback.onResponse(info);
                        });
                    }, (String s, int i, String e) -> {
                        NumericReplyException exception = new NumericReplyException(i, e);
                        if (errorCallback != null)
                            errorCallback.onError(exception);
                        ret.setExecutionException(exception);
                    }))
                // Query the target nick's server as well: remote servers can supply
                // RPL_WHOISIDLE (317) even when a local WHOIS omits it.
                sendCommand("WHOIS", false, nick, nick);
        }, errorCallback);
        return ret;
    }

    @Override
    public Future<Void> joinChannels(List<String> channels, ResponseCallback<Void> callback,
                                     ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            StringBuilder cmd = new StringBuilder();
            for (String channel : channels) {
                if (channel.length() == 0)
                    continue;
                if (!getServerConnectionData().getSupportList().getSupportedChannelTypes().contains(channel.charAt(0))) {
                    getServerConnectionData().onChannelJoined(channel);
                    continue;
                }
                if (cmd.length() > 0)
                    cmd.append(",");
                cmd.append(channel);
            }
            if (cmd.length() > 0)
                sendCommand("JOIN", true, cmd.toString());
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> leaveChannel(String channel, String reason, ResponseCallback<Void> callback,
                                     ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            if (channel.length() == 0)
                return null;
            if (!getServerConnectionData().getSupportList().getSupportedChannelTypes().contains(channel.charAt(0)))
                getServerConnectionData().onChannelLeft(channel);
            else
                sendCommand("PART", true, channel, reason);
            return null;
        }, callback, errorCallback);
    }

    public Future<Void> sendCommandRaw(String command, ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            sendCommandRaw(command, true);
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> sendCommand(String command, boolean isLastArgFullLine, String[] args,
                                    ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            sendCommand(command, isLastArgFullLine, args);
            return null;
        }, callback, errorCallback);
    }

    private void addLocalEcho(String cmd, String channel, String message, Map<String, String> tags,
                              MessageInfo.DeliveryState state, String error) {
        try {
            List<String> params = new ArrayList<>();
            params.add(channel);
            params.add(message);
            selfMessageHandler.handleLocal(getServerConnectionData(), new MessagePrefix(getServerConnectionData().getUserNick()), cmd, params, tags, state, error);
        } catch (Exception ignored) {
            // it failed, but we don't really care - the message might have been sent to a channel which we have not
            // joined, which is perfectly valid but will cause the code above to raise an exception
        }
    }

    private void sendMessageInternal(String cmd, String channel, String message) throws IOException {
        OutgoingMessageTracker outgoing = getServerConnectionData().getOutgoingMessages();
        synchronized (outgoing) {
            boolean serverEcho = getServerConnectionData().getCapabilityManager().isEnabled("echo-message");
            try {
                sendCommand(cmd, true, channel, message);
            } catch (IOException e) {
                addLocalEcho(cmd, channel, message, null, MessageInfo.DeliveryState.FAILED, "IO");
                throw e;
            }
            addLocalEcho(cmd, channel, message, null, serverEcho ? MessageInfo.DeliveryState.PENDING :
                    MessageInfo.DeliveryState.UNCONFIRMED, null);
        }
    }

    /** Send a reply to a single target. The text includes a legacy-readable nickname prefix. */
    public Future<Void> sendReply(String channel, String originalNick, String originalId, String message,
                                  ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            boolean tagged = getServerConnectionData().getCapabilityManager().isEnabled("message-tags");
            boolean serverEcho = getServerConnectionData().getCapabilityManager().isEnabled("echo-message");
            ReplyWire reply = ReplyWire.create(channel, originalNick, originalId, message, tagged, charset);
            synchronized (getServerConnectionData().getOutgoingMessages()) {
                try {
                    synchronized (socketOutputStream) {
                        socketOutputStream.write(reply.bytes);
                        socketOutputStream.flush();
                    }
                } catch (IOException e) {
                    addLocalEcho("PRIVMSG", channel, reply.text, reply.tags, MessageInfo.DeliveryState.FAILED, "IO");
                    throw e;
                }
                addLocalEcho("PRIVMSG", channel, reply.text, reply.tags, serverEcho ?
                        MessageInfo.DeliveryState.PENDING : MessageInfo.DeliveryState.UNCONFIRMED, null);
            }
            return null;
        }, callback, errorCallback);
    }

    public Future<Void> sendMessage(String channel, String message, boolean notice, boolean split,
                                     ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return executor.queue(() -> {
            String cmd = notice ? "NOTICE" : "PRIVMSG";
            if (split) {
                String[] messages = MessageSplitHelper.split(getServerConnectionData(), channel, message, notice);
                for (String submsg : messages)
                    sendMessageInternal(cmd, channel, submsg);
            } else {
                sendMessageInternal(cmd, channel, message);
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> sendMessage(String channel, String message, ResponseCallback<Void> callback,
                                    ResponseErrorCallback errorCallback) {
        return sendMessage(channel, message, false, true, callback, errorCallback);
    }

    @Override
    public Future<Void> sendNotice(String channel, String message, ResponseCallback<Void> callback,
                                   ResponseErrorCallback errorCallback) {
        return sendMessage(channel, message, true, true, callback, errorCallback);
    }

    private void connectSync(IRCConnectionRequest request) throws IOException {
        try {
            getServerConnectionData().reset();
            charset = request.getCharset();
            if (request.isUsingSSL()) {
                socket = request.getSSLSocketFactory().createSocket(request.getServerIP(), request.getServerPort());
                HostnameVerifier hostnameVerifier = request.getSSLHostnameVerifier();
                if (hostnameVerifier != null) {
                    SSLSocket sslSocket = (SSLSocket) socket;
                    sslSocket.setUseClientMode(true);
                    sslSocket.startHandshake();
                    if (!hostnameVerifier.verify(request.getServerIP(), sslSocket.getSession()))
                        throw new SSLPeerUnverifiedException("Failed to verify hostname: " + request.getServerIP());
                }
            } else {
                socket = new Socket(request.getServerIP(), request.getServerPort());
            }
            socketInputStream = socket.getInputStream();
            socketOutputStream = socket.getOutputStream();
            System.out.println("IRC transport: socket opened; ssl=" + request.isUsingSSL() +
                    ", keepAlive=" + socket.getKeepAlive() + ", soTimeout=" +
                    socket.getSoTimeout());
            sendCommand(false, "CAP", false, "LS", "302");
            if (request.getServerPass() != null)
                sendCommand(false, "PASS", request.getServerPass().contains(" ") ||
                        request.getServerPass().length() == 0 || request.getServerPass().startsWith(":"),
                        request.getServerPass());
            connectRequestNick(request.getNickList(), 0);
            sendCommand("USER", true, request.getUser(), String.valueOf(request.getUserMode()), "*", request.getRealName());
            System.out.println("Sent inital commands");
        } catch (Throwable t) {
            disconnect(false);
            socket = null;
            socketInputStream = null;
            socketOutputStream = null;
            throw t;
        }

        Thread thread = new Thread(this::handleInput);
        thread.setName("IRC Connection Handler");
        thread.start();
    }

    @Override
    public void notifyMotdReceived() {
        super.notifyMotdReceived();
        getServerConnectionData().getCommandHandlerList().getHandler(NickCommandHandler.class).cancel(
                getServerConnectionData().getUserNick());
        if (connectCallback != null)
            connectCallback.onResponse(null);
        connectCallback = null;
        connectErrorCallback = null;
    }

    private void connectRequestNick(List<String> nickList, int index) throws IOException {
        getServerConnectionData().setUserNick(nickList.get(index));
        getServerConnectionData().getCommandHandlerList().getHandler(NickCommandHandler.class).onRequested(
                nickList.get(0), null, (String n, int i, String err) -> {
                    if (i == NickCommandHandler.ERR_NICKNAMEINUSE) {
                        // Try next nickname
                        if (index + 1 >= nickList.size()) {
                            if (connectErrorCallback != null)
                                connectErrorCallback.onError(new ChatApiException("No available nickname"));
                            return;
                        }
                        try {
                            connectRequestNick(nickList, index + 1);
                        } catch (IOException e) {
                            if (connectErrorCallback != null)
                                connectErrorCallback.onError(new ChatApiException("Failed to request nickname"));
                        }
                    }
                });
        sendCommand(false, "NICK", false, nickList.get(index));
    }

    public interface DisconnectListener {
        void onDisconnected(IRCConnection connection, Exception reason);
    }

}
