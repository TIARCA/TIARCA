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

import java.io.IOException;
import java.util.*;
import java.util.concurrent.Future;
import java.util.concurrent.Callable;
import java.net.SocketTimeoutException;

public class IRCConnection extends ServerConnectionApi {

    private final MessageCommandHandler selfMessageHandler = new MessageCommandHandler();

    private volatile Attempt active;
    private boolean disposed;
    private final MessageHandler inputHandler;
    private final List<DisconnectListener> disconnectListeners = new ArrayList<>();
    private final SimpleRequestExecutor executor = new SimpleRequestExecutor("TiarcaIRC");

    private static final class Attempt {
        final IRCConnectionRequest request;
        final IrcTransport transport;
        final SettableFuture<Void> result = new SettableFuture<>();
        final ResponseCallback<Void> connected;
        final ResponseErrorCallback failed;
        boolean registered;

        Attempt(IRCConnectionRequest request,ResponseCallback<Void> connected,ResponseErrorCallback failed) {
            this.request=request;
            transport=new IrcTransport(request.getCharset());
            this.connected=connected;
            this.failed=failed;
        }
    }

    private Attempt requireAttempt() throws IOException {
        Attempt attempt=active;
        if(attempt==null||attempt.transport.cancelled())throw new IOException("IRC transport disconnected");
        return attempt;
    }

    public IRCConnection() {
        super(new ServerConnectionData());
        inputHandler = new MessageHandler(getServerConnectionData());
        getServerConnectionData().setUserInfoApi(new SimpleUserInfoApi());
        getServerConnectionData().setMessageStorageApi(new SimpleMessageStorageApi());
    }

    private void sendCommandRaw(String string, boolean flush) throws IOException {
        Attempt attempt=requireAttempt();
        byte[] data=(string+"\r\n").getBytes(attempt.request.getCharset());
        if(data.length>512)throw new IOException("Too long message");
        if(string.indexOf('\r')>=0||string.indexOf('\n')>=0||string.indexOf(0)>=0)
            throw new IOException("Invalid IRC command");
        attempt.transport.write(data,flush);
        // Keep auth and arbitrary message contents out of the system log.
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

    private void runAttempt(Attempt attempt) {
        Exception reason;
        try {
            attempt.transport.checkOpen();
            getServerConnectionData().reset();
            attempt.transport.open(attempt.request);
            sendCommand(false,"CAP",false,"LS","302");
            String pass=attempt.request.getServerPass();
            if(pass!=null)sendCommand(false,"PASS",pass.contains(" ")||pass.isEmpty()||pass.startsWith(":"),pass);
            connectRequestNick(attempt,0);
            sendCommand("USER",true,attempt.request.getUser(),
                    String.valueOf(attempt.request.getUserMode()),"*",attempt.request.getRealName());
            // Only the reader processes server events. Writes remain serialized separately.
            Thread reader=new Thread(()->readAttempt(attempt),"IRC Connection Handler");
            reader.start();
            return;
        } catch(Exception error){reason=error;}
        finish(attempt,reason);
    }

    private void readAttempt(Attempt attempt) {
        Exception reason;
        try {
            while(true) {
                String line=attempt.transport.readLine();
                attempt.transport.checkOpen();
                try {inputHandler.handleLine(line);}
                catch(InvalidMessageException error) {
                    getServerConnectionData().getServerStatusData().addMessage(new StatusMessageInfo(
                            null,new Date(),StatusMessageInfo.MessageType.UNHANDLED_MESSAGE,line));
                }
            }
        } catch(IOException|RuntimeException error){reason=error;}
        finish(attempt,reason);
    }

    private void finish(Attempt attempt,Exception error) {
        Exception reason=attempt.transport.stop(error);
        attempt.transport.release();
        boolean registered;
        synchronized(this) {
            if(active!=attempt)return;
            registered=attempt.registered;
        }
        try {
            getServerConnectionData().getOutgoingMessages().disconnected();
            if(registered) {
                getServerConnectionData().addLocalMessageToAllChannels(new MessageInfo(null,new Date(),null,MessageInfo.MessageType.DISCONNECT_WARNING));
                getServerConnectionData().getServerStatusData().addMessage(new StatusMessageInfo(null,new Date(),StatusMessageInfo.MessageType.DISCONNECT_WARNING,null));
            }
        } catch(RuntimeException failure){reason.addSuppressed(failure);}
        getServerConnectionData().getWhoSnapshotCollector().cancel();
        getServerConnectionData().getCommandHandlerList().notifyDisconnected();
        synchronized(this){if(active==attempt)active=null;}
        if(!registered) {
            attempt.result.setExecutionException(reason);
            if(attempt.failed!=null)attempt.failed.onError(reason);
        } else {
            List<DisconnectListener> listeners;
            synchronized(disconnectListeners){listeners=new ArrayList<>(disconnectListeners);}
            for(DisconnectListener listener:listeners){
                try{listener.onDisconnected(this,reason);}
                catch(RuntimeException failure){failure.printStackTrace();}
            }
        }
    }

    public Future<Void> connect(IRCConnectionRequest request,ResponseCallback<Void> callback,
                                ResponseErrorCallback errorCallback) {
        Attempt attempt=new Attempt(request.copy(),callback,errorCallback);
        synchronized(this) {
            if(!disposed&&active==null) {
                active=attempt;
                executor.queue(()->runAttempt(attempt));
                return attempt.result;
            }
        }
        IOException error=new IOException("IRC transport already active or disposed");
        attempt.result.setExecutionException(error);
        if(errorCallback!=null)errorCallback.onError(error);
        return attempt.result;
    }

    public void disconnect(boolean cleanly) {
        Attempt attempt=active;
        if(attempt!=null)attempt.transport.stop(new IOException("IRC transport closed locally"));
    }

    /** True only after the reader has finished handling the disconnected transport. */
    public boolean isFullyStopped() { return active==null; }

    /** Permanently release the command worker when the owning server is removed. */
    public synchronized void dispose() {
        disposed=true;
        disconnect(false);
        executor.shutdown();
    }

    private <T> Future<T> queue(Callable<T> task,ResponseCallback<T> callback,ResponseErrorCallback errorCallback){
        Attempt expected=active;
        return executor.queue(()->{
            if(expected!=active)throw new IOException("IRC transport changed");
            return task.call();
        },callback,errorCallback);
    }

    private void queue(SettableFuture<?> result,SimpleRequestExecutor.ExceptionRunnable task,ResponseErrorCallback errorCallback){
        Attempt expected=active;
        executor.queue(result,()->{
            if(expected!=active)throw new IOException("IRC transport changed");
            task.run();
        },errorCallback);
    }

    public Future<Void> disconnect(ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return queue(() -> {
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
        return queue(() -> {
            sendCommand("QUIT", true, message);
            disconnect(true);
            return null;
        }, callback, errorCallback);
    }

    private static final class PingProbe extends SettableFuture<Void> {
        final Attempt attempt;
        volatile long sentAt;
        PingProbe(Attempt attempt){this.attempt=attempt;}
    }

    public Future<Void> sendPing(ResponseCallback<Void> callback,ResponseErrorCallback errorCallback) {
        String id=UUID.randomUUID().toString();
        PingProbe probe=new PingProbe(active);
        queue(probe,()->{
            if(probe.attempt!=requireAttempt())throw new IOException("IRC transport changed");
            getServerConnectionData().getCommandHandlerList().getHandler(PongCommandHandler.class).onRequested(
                    id,completion(probe,callback),rejection(probe,errorCallback));
            sendCommand("PING",true,id);
            probe.sentAt=System.nanoTime();
        },errorCallback);
        return probe;
    }

    /** Return the remaining deadline in ms, or -1 if this probe no longer applies. */
    public long expirePing(Future<Void> future,long timeoutMillis){
        if(!(future instanceof PingProbe))return -1;
        PingProbe probe=(PingProbe)future;
        long sent=probe.sentAt;
        if(sent==0||probe.isDone()||probe.attempt!=active)return -1;
        long remaining=timeoutMillis-(System.nanoTime()-sent)/1000000L;
        if(remaining>0)return remaining;
        probe.attempt.transport.stop(new SocketTimeoutException("IRC PONG not received"));
        return -1;
    }

    @Override
    public Future<WhoisInfo> sendWhois(String nick, ResponseCallback<WhoisInfo> callback, ResponseErrorCallback errorCallback) {
        SettableFuture<WhoisInfo> ret = new SettableFuture<>();
        queue(ret, () -> {
            // Before numeric 001, a server may reject WHOIS without completing the
            // normal 311/318 reply. Let the UI offer an immediate retry instead.
            requireAttempt();
            if (getServerConnectionData().getRegistrationTimeMillis() == 0L)
                throw new ChatApiException("WHOIS unavailable before server registration");
            if (getServerConnectionData().getCommandHandlerList().getHandler(WhoisCommandHandler.class).onRequested(
                    nick,completion(ret,callback),rejection(ret,errorCallback)))
                // Query the target nick's server as well: remote servers can supply
                // RPL_WHOISIDLE (317) even when a local WHOIS omits it.
                sendCommand("WHOIS", false, nick, nick);
        }, errorCallback);
        return ret;
    }

    private <T> RequestResponseCommandHandler.Callback<T> completion(SettableFuture<T> result,ResponseCallback<T> callback){
        return value->{
            result.set(value);
            if(callback!=null)executor.queue(()->callback.onResponse(value));
        };
    }

    private static RequestResponseCommandHandler.ErrorCallback<String> rejection(SettableFuture<?> result,ResponseErrorCallback callback){
        return (nick,code,text)->{
            NumericReplyException error=new NumericReplyException(code,text);
            result.setExecutionException(error);
            if(callback!=null)callback.onError(error);
        };
    }

    @Override
    public Future<Void> joinChannels(List<String> channels, ResponseCallback<Void> callback,
                                     ResponseErrorCallback errorCallback) {
        return queue(() -> {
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
        return queue(() -> {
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
        return queue(() -> {
            sendCommandRaw(command, true);
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> sendCommand(String command, boolean isLastArgFullLine, String[] args,
                                    ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return queue(() -> {
            sendCommand(command, isLastArgFullLine, args);
            return null;
        }, callback, errorCallback);
    }

    private void addLocalEcho(MessagePrefix sender,String cmd,String channel,String message,Map<String,String> tags,
                              MessageInfo.DeliveryState state, String error) {
        try {
            List<String> params = new ArrayList<>();
            params.add(channel);
            params.add(message);
            selfMessageHandler.handleLocal(getServerConnectionData(),sender,cmd,params,tags,state,error);
        } catch (Exception failure) {
            System.err.println("IRC local echo failed: "+failure.getClass().getSimpleName());
        }
    }

    private void sendWithEcho(String cmd,String channel,String text,Map<String,String> tags,
                              SimpleRequestExecutor.ExceptionRunnable send) throws Exception {
        synchronized(getServerConnectionData().getOutgoingMessages()) {
            boolean echo=getServerConnectionData().getCapabilityManager().isEnabled("echo-message");
            MessagePrefix sender=new MessagePrefix(getServerConnectionData());
            try {send.run();}
            catch(IOException error){
                addLocalEcho(sender,cmd,channel,text,tags,MessageInfo.DeliveryState.FAILED,"IO");
                throw error;
            }
            addLocalEcho(sender,cmd,channel,text,tags,echo?MessageInfo.DeliveryState.PENDING:
                    MessageInfo.DeliveryState.UNCONFIRMED,null);
        }
    }

    private void sendMessageInternal(String cmd,String channel,String text) throws Exception {
        sendWithEcho(cmd,channel,text,null,()->sendCommand(cmd,true,channel,text));
    }

    /** Send a reply to a single target, with a legacy-readable nickname prefix. */
    public Future<Void> sendReply(String channel,String originalNick,String originalId,String message,
                                  ResponseCallback<Void> callback,ResponseErrorCallback errorCallback) {
        return queue(()->{
            boolean tagged=getServerConnectionData().getCapabilityManager().isEnabled("message-tags");
            Attempt attempt=requireAttempt();
            ReplyWire reply=ReplyWire.create(channel,originalNick,originalId,message,tagged,attempt.request.getCharset());
            sendWithEcho("PRIVMSG",channel,reply.text,reply.tags,()->attempt.transport.write(reply.bytes,true));
            return null;
        },callback,errorCallback);
    }

    public Future<Void> sendMessage(String channel, String message, boolean notice, boolean split,
                                     ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return queue(() -> {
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

    @Override public void notifyMotdReceived() {
        Attempt attempt=active;
        synchronized(this) {
            if(attempt==null||attempt!=active||attempt.registered||attempt.transport.cancelled())return;
            attempt.registered=true;
        }
        getServerConnectionData().getCommandHandlerList().getHandler(NickCommandHandler.class).cancel(
                getServerConnectionData().getUserNick());
        attempt.result.set(null);
        if(attempt.connected!=null)attempt.connected.onResponse(null);
    }

    private void connectRequestNick(Attempt attempt,int index) throws IOException {
        List<String> nicks=attempt.request.getNickList();
        if(nicks==null||index>=nicks.size())throw new IOException("No available nickname");
        String nick=nicks.get(index);
        getServerConnectionData().setUserNick(nick);
        getServerConnectionData().getCommandHandlerList().getHandler(NickCommandHandler.class)
                .onRequested(nick,null,(n,i,error)->{
                    if(i==NickCommandHandler.ERR_NICKNAMEINUSE) {
                        try {connectRequestNick(attempt,index+1);}
                        catch(IOException failure){attempt.transport.stop(failure);}
                    }
                });
        sendCommand(false,"NICK",false,nick);
    }

    public interface DisconnectListener {
        void onDisconnected(IRCConnection connection, Exception reason);
    }

}
