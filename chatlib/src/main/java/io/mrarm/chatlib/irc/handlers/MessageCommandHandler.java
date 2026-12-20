package io.mrarm.chatlib.irc.handlers;

import io.mrarm.chatlib.NoSuchChannelException;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.irc.*;
import io.mrarm.chatlib.irc.dcc.DCCClientManager;
import io.mrarm.chatlib.irc.dcc.DCCServerManager;
import io.mrarm.chatlib.irc.dcc.DCCUtils;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

public class MessageCommandHandler implements CommandHandler {

    private long ctcpLastReplySeconds = 0L;
    private int ctcpSecondReplyCount = 0;
    private String ctcpVersionReply = "Chatlib:unknown:unknown";
    private DCCServerManager dccServerManager;
    private DCCClientManager dccClientManager;
    private CtcpCommandObserver ctcpCommandObserver;

    @Override
    public Object[] getHandledCommands() {
        return new Object[] { "PRIVMSG", "NOTICE" };
    }

    public void setCtcpVersionReply(String str) {
        ctcpVersionReply = str;
    }

    public void setCtcpVersionReply(String clientName, String clientVersion, String system) {
        setCtcpVersionReply(clientName + ":" + clientVersion + ":" + system);
    }

    public void setDCCServerManager(DCCServerManager dccServerManager) {
        this.dccServerManager = dccServerManager;
    }

    public void setDCCClientManager(DCCClientManager dccClientManager) {
        this.dccClientManager = dccClientManager;
    }

    public void setCtcpCommandObserver(CtcpCommandObserver observer) {
        ctcpCommandObserver = observer;
    }

    @Override
    public void handle(ServerConnectionData connection, MessagePrefix sender, String command,
                       List<String> params, Map<String, String> tags)
            throws InvalidMessageException {
        handleWithState(connection, sender, command, params, tags, MessageInfo.DeliveryState.NONE, null);
    }

    public void handleLocal(ServerConnectionData connection, MessagePrefix sender, String command,
                            List<String> params, Map<String, String> tags, MessageInfo.DeliveryState state,
                            String error) throws InvalidMessageException {
        // The sent message must always reach storage, even if identity routing fails.
        List<Runnable> completions = new ArrayList<>();
        if ("PRIVMSG".equals(command) && !params.isEmpty()) {
            for (String nick : params.get(0).split(",")) {
                try {
                    Runnable completion = connection.beginPrivateLocalEcho(nick);
                    if (completion != null) completions.add(completion);
                } catch (RuntimeException ignored) { /* Do not lose the local echo. */ }
            }
        }
        try {
            handleWithState(connection, sender, command, params, tags, state, error);
        } finally {
            for (Runnable completion : completions) {
                try { completion.run(); }
                catch (RuntimeException ignored) { /* Keep the IRC connection usable. */ }
            }
        }
    }

    private void handleWithState(ServerConnectionData connection, MessagePrefix sender, String command,
                                 List<String> params, Map<String, String> tags,
                                 MessageInfo.DeliveryState state, String error) throws InvalidMessageException {
        try {
            MessageInfo.MessageType type = (command.equals("NOTICE") ? MessageInfo.MessageType.NOTICE :
                    MessageInfo.MessageType.NORMAL);
            UUID userUUID = null;
            if (sender != null)
                userUUID = connection.getUserInfoApi().resolveUser(sender.getNick(), sender.getUser(),
                        sender.getHost(), null, null).get();
            boolean automated = isAutomatedSender(connection, sender, tags);
            String[] targetChannels = CommandHandler.getParamWithCheck(params, 0).split(",");

            String text = CommandHandler.getParamWithCheck(params, 1);
            if ("NOTICE".equals(command) && sender != null &&
                    sender.getUser() == null && sender.getHost() == null) {
                connection.notifyServerNotice(text);
            }
            if (text.indexOf('\20') != -1)
                text = lowDequote(text);
            int ctcpS = text.indexOf('\01');
            int ctcpE = text.lastIndexOf('\01');
            if (ctcpS != -1 && ctcpE != -1 && sender != null) {
                for (String ctcpCommand : text.substring(ctcpS, ctcpE).split("\01"))
                    processCtcp(connection, sender, userUUID, targetChannels,
                            ctcpCommand.indexOf('\134') == -1 ? ctcpCommand : ctcpDequote(ctcpCommand),
                            type == MessageInfo.MessageType.NOTICE, tags, automated, state, error);
                if (ctcpS == 0 && ctcpE == text.length() - 1)
                    return;
                text = text.substring(0, ctcpS) + text.substring(ctcpE + 1, text.length());
            }

            for (String rawChannel : targetChannels) {
                String channel = resolveStatusMessageTarget(connection, rawChannel);
                ChannelData channelData = null;
                try {
                    channelData = connection.getJoinedChannelData(channel);
                } catch (NoSuchChannelException ignored) {
                }
                boolean isSelfMessage = sender != null && sender.getNick() != null &&
                        sender.getNick().equalsIgnoreCase(connection.getUserNick());
                if (sender == null || (channelData == null && sender.getUser() == null &&
                        sender.getHost() == null && !isSelfMessage)) {
                    connection.getServerStatusData().addMessage(new StatusMessageInfo(sender != null ?
                            sender.getServerName() : null, new Date(), StatusMessageInfo.MessageType.NOTICE, text));
                    continue;
                }

                if (channel.equalsIgnoreCase(connection.getUserNick()) || channelData == null) {
                    channelData = getChannelData(connection, sender, channel);
                    if (channelData == null)
                        continue;
                }
                MessageInfo.Builder builder = new MessageInfo.Builder(
                        observedSender(connection,sender,userUUID,channelData,automated,state), text, type);
                builder.setStatusMessage(connection.getSupportList()
                        .getStatusMessageChannel(rawChannel) != null);
                channelData.addChatMessage(builder, tags, rawChannel, state, error);
            }
        } catch (InterruptedException | ExecutionException e) {
            throw new RuntimeException(e);
        }
    }

    private MessageSenderInfo observedSender(ServerConnectionData connection, MessagePrefix sender,
                                             UUID userUUID,ChannelData channel,boolean automated,MessageInfo.DeliveryState state) {
        ChannelData.Member member = channel == null || userUUID == null ? null :
                channel.getMember(userUUID);
        boolean local=state!=MessageInfo.DeliveryState.NONE;
        IrcIdentityCache.Identity identity=local?sender.getLocalIdentity():connection.getIdentityCache().get(sender.getNick());
        boolean sameMask=identity!=null&&(local||(sender.getUser()!=null&&sender.getHost()!=null
                &&sender.getUser().equals(identity.ident)&&sender.getHost().equalsIgnoreCase(identity.host)));
        String account = sameMask && identity.accountKnown ? (identity.account == null ? "*" : identity.account) : null;
        String realname = sameMask ? identity.realname : null;
        return new MessageSenderInfo(sender.getNick(), sender.getUser(), sender.getHost(),
                member == null ? null : member.getNickPrefixes(), userUUID, automated,
                true, member != null, account, realname);
    }

    private boolean isAutomatedSender(ServerConnectionData connection, MessagePrefix sender,
                                      Map<String, String> tags) {
        if (sender == null)
            return false;
        boolean botTag = tags != null &&
                (tags.containsKey("bot") || tags.containsKey("draft/bot"));
        if (botTag)
            AutomatedSenderRegistry.rememberBot(connection, sender.getNick());
        return botTag || AutomatedSenderRegistry.isBot(connection, sender.getNick()) ||
                AutomatedSenderRegistry.isTrustedServiceIdentity(
                        sender.getNick(), sender.getUser(), sender.getHost());
    }

    private void processCtcp(ServerConnectionData connection, MessagePrefix sender, UUID userUUID,
                             String[] targetChannels, String data, boolean notice,
                             Map<String, String> tags, boolean automated,
                             MessageInfo.DeliveryState state, String error)
            throws InterruptedException, ExecutionException, InvalidMessageException {
        int iof = data.indexOf(' ');
        String command = iof == -1 ? data : data.substring(0, iof);
        String args = data.substring(iof + 1);
        // A server echo of our outgoing CTCP request is not an incoming request.
        // ACTION is the exception: it is a visible chat message and must be stored.
        if (!command.equals("ACTION") && sender.getNick().equalsIgnoreCase(connection.getUserNick()))
            return;
        if (ctcpCommandObserver != null)
            ctcpCommandObserver.onCommand(command, notice);
        if (command.equals("ACTION")) {
            for (String rawChannel : targetChannels) {
                String channel = resolveStatusMessageTarget(connection, rawChannel);
                ChannelData channelData = getChannelData(connection, sender, channel);
                if (channelData == null)
                    continue;
                MessageInfo.Builder builder = new MessageInfo.Builder(
                        observedSender(connection,sender,userUUID,channelData,automated,state), args,
                        MessageInfo.MessageType.ME);
                builder.setStatusMessage(connection.getSupportList()
                        .getStatusMessageChannel(rawChannel) != null);
                channelData.addChatMessage(builder, tags, rawChannel, state, error);
            }
        } else if (command.equals("PING") && !notice) {
            if (!rateLimitCtcpCommand() || args.length() > 32)
                return;
            for (int i = 0; i < args.length(); i++) {
                if (args.charAt(i) < ' ')
                    return;
            }
            connection.getServerStatusData().addMessage(new StatusMessageInfo(sender.getNick(),
                    new Date(), StatusMessageInfo.MessageType.CTCP_PING, null));
            connection.getApi().sendNotice(sender.getNick(), "\01PING " + args + "\01", null, null);
        } else if (command.equals("VERSION") && !notice) {
            if (!rateLimitCtcpCommand())
                return;
            connection.getServerStatusData().addMessage(new StatusMessageInfo(sender.getNick(),
                    new Date(), StatusMessageInfo.MessageType.CTCP_VERSION, null));
            connection.getApi().sendNotice(sender.getNick(), "\01VERSION " + ctcpVersionReply + "\01", null, null);
        } else if (command.equals("DCC")) {
            if (args.startsWith("RESUME ") && dccServerManager != null && rateLimitCtcpCommand()) {
                args = args.substring(7);
                int filenameLen = DCCUtils.getFilenameLength(args);
                String filename = args.substring(0, filenameLen);
                String[] otherArgs = args.substring(filenameLen +
                        (filenameLen < args.length() && args.charAt(filenameLen) == ' ' ? 1 : 0))
                        .split(" ");
                int port = -1;
                long offset = -1;
                try {
                    port = Integer.parseInt(otherArgs[0]);
                    offset = Long.parseLong(otherArgs[1]);
                } catch (Exception ignored) {
                    throw new InvalidMessageException("DCC RESUME: invalid numeric values");
                }
                if (offset < 0)
                    throw new InvalidMessageException("DCC RESUME: offset must be non-negative");

                if (dccServerManager.continueUpload(connection, sender.getNick(), filename, port, offset)) {
                    connection.getApi().sendMessage(sender.getNick(), "\01DCC ACCEPT " + filename + " " +
                            otherArgs[0] + " " + otherArgs[1] + "\01", null, null);
                }
            }
            if (args.startsWith("SEND ") && dccClientManager != null) {
                args = args.substring(5);
                int filenameLen = DCCUtils.getFilenameLength(args);
                String filename = args.substring(0, filenameLen);
                String[] otherArgs = args.substring(filenameLen +
                        (filenameLen < args.length() && args.charAt(filenameLen) == ' ' ? 1 : 0))
                        .split(" ");
                String ip = null;
                int port = -1;
                long size = -1;
                int reverseId = -1;
                try {
                    ip = DCCUtils.convertIPFromCommand(otherArgs[0]);
                    port = Integer.parseInt(otherArgs[1]);
                    size = Long.parseLong(otherArgs[2]);
                    if (otherArgs.length > 3)
                        reverseId = Integer.parseInt(otherArgs[3]);
                } catch (Exception ignored) {
                    throw new InvalidMessageException("DCC RESUME: invalid numeric values");
                }
                if (otherArgs.length > 3 && port == 0) {
                    if (dccClientManager != null)
                        dccClientManager.onFileOfferedUsingReverse(connection, sender, filename,
                                size, reverseId);
                    return;
                }
                if (otherArgs.length > 3) {
                    if (dccServerManager != null)
                        dccServerManager.handleReverseUploadResponse(connection, sender.getNick(),
                                filename, reverseId, ip, port);
                    return;
                }

                dccClientManager.onFileOffered(connection, sender, filename, ip, port, size);
            }
        }
    }

    public interface CtcpCommandObserver {
        void onCommand(String command, boolean notice);
    }

    private boolean rateLimitCtcpCommand() {
        long t = System.currentTimeMillis() / 1000L;
        if (t != ctcpLastReplySeconds) {
            ctcpLastReplySeconds = t;
            ctcpSecondReplyCount = 1;
            return true;
        }
        return (++ctcpSecondReplyCount <= 3);
    }

    private String resolveStatusMessageTarget(ServerConnectionData connection, String target) {
        if (target == null || target.length() < 2 || connection.shouldSeparateStatusMessageTargets())
            return target;
        String channel = connection.getSupportList().getStatusMessageChannel(target);
        return channel == null ? target : channel;
    }

    private ChannelData getChannelData(ServerConnectionData connection, MessagePrefix sender,
                                       String channel) {
        boolean isDirectMessage = (channel.equalsIgnoreCase(connection.getUserNick()) ||
                channel.equalsIgnoreCase(sender.getNick()));
        if (isDirectMessage)
            channel = sender.getNick();
        try {
            return connection.getJoinedChannelData(channel);
        } catch (NoSuchChannelException exception) {
            if (isDirectMessage || (channel.length() > 0 &&
                    !connection.getSupportList().getSupportedChannelTypes().contains(channel.charAt(0)))) {
                connection.onChannelJoined(channel);
                try {
                    return connection.getJoinedChannelData(channel);
                } catch (NoSuchChannelException e) {
                    return null;
                }
            }
            return null;
        }
    }

    private String lowDequote(String text) {
        int len = text.length();
        StringBuilder outpBuilder = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\020' && i + 1 < len) {
                int cc = text.charAt(++i);
                switch (cc) {
                    case '0':
                        outpBuilder.append(0);
                        break;
                    case 'n':
                        outpBuilder.append('\n');
                        break;
                    case 'r':
                        outpBuilder.append('\r');
                        break;
                    case '\20':
                        outpBuilder.append('\20');
                        break;
                    default:
                        --i;
                }
            } else {
                outpBuilder.append(c);
            }
        }
        return outpBuilder.toString();
    }

    private String ctcpDequote(String text) {
        StringBuilder outpBuilder = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\134') {
                if (i + 1 < text.length() && text.charAt(i + 1) == 'a') {
                    outpBuilder.append('\01');
                    i++;
                }
            } else {
                outpBuilder.append(c);
            }
        }
        return outpBuilder.toString();
    }
}
