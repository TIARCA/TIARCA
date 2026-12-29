package io.mrarm.irc.irc;

import java.util.Date;
import java.util.List;
import java.util.Map;

import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.irc.CommandHandler;
import io.mrarm.chatlib.irc.InvalidMessageException;
import io.mrarm.chatlib.irc.MessagePrefix;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.ServerConnectionInfo;

/** Routes trusted IRC service queries to the server status tab. */
public final class ServiceMessageCommandHandler implements CommandHandler {

    private final CommandHandler delegate;
    private final ServerConnectionInfo connection;
    private final SimosnapVerificationManager simosnapVerification;

    public ServiceMessageCommandHandler(CommandHandler delegate,
                                        ServerConnectionInfo connection) {
        this.delegate = delegate;
        this.connection = connection;
        this.simosnapVerification = new SimosnapVerificationManager(connection);
    }

    @Override
    public Object[] getHandledCommands() {
        return new Object[]{"PRIVMSG", "NOTICE"};
    }

    @Override
    public void handle(ServerConnectionData data, MessagePrefix prefix, String command,
                       List<String> params, Map<String, String> tags)
            throws InvalidMessageException {
        String target = CommandHandler.getParamOrNull(params, 0);
        String text = CommandHandler.getParamOrNull(params, 1);
        String nick = prefix == null ? null : prefix.getNick();
        String user = prefix == null ? null : prefix.getUser();
        String host = prefix == null ? null : prefix.getHost();
        boolean direct = target != null && target.equalsIgnoreCase(data.getUserNick());
        boolean ctcp = text != null && text.length() > 1 && text.charAt(0) == '\u0001';

        // Observe server-origin NOTICEs before normal routing. SimosNap's guest verification can
        // target a pseudo-client such as AUTH while the connection is still being established,
        // so it must not depend on the target already matching our final nickname.
        boolean serverOriginNotice = "NOTICE".equalsIgnoreCase(command) && !ctcp &&
                prefix != null && user == null && host == null;
        if (serverOriginNotice)
            simosnapVerification.observeServerNotice(prefix.getServerName(), text);

        // InspIRCd confirms successful ACCEPT add/remove operations using direct server NOTICEs.
        // Observe those before normal message routing so ACCEPT state does not depend on
        // which server-status view is currently visible.
        boolean serverNotice = serverOriginNotice && direct;
        if (serverNotice)
            CallerIdAcceptManager.observeServerNotice(connection, text);

        // A syntactically unusual server line may have no prefix. It cannot be classified as a
        // trusted service user, but it still belongs to the normal delegate path and must never
        // terminate the IRC connection handler thread.
        if (prefix != null && direct && !ctcp && !connection.hasOpenConversation(nick) &&
                connection.isTrustedService(nick, user, host)) {
            // The delegate normally publishes server-origin NOTICEs. If this wrapper consumes
            // one as trusted service traffic, publish it here so observers still see it once.
            if (serverOriginNotice)
                data.notifyServerNotice(text);
            connection.rememberServiceNick(nick);
            data.getServerStatusData().addMessage(new StatusMessageInfo(nick, new Date(),
                    StatusMessageInfo.MessageType.NOTICE, text));
            return;
        }
        // A reused nickname must not inherit the previous tab alias. Physical
        // private-history ownership is now resolved by the storage router.
        boolean livePrivate=false;
        if(direct&&!ctcp&&"PRIVMSG".equals(command)&&text!=null&&user!=null&&host!=null&&nick!=null
                &&!tags.containsKey("batch")&&!connection.isTrustedService(nick,user,host)) {
            try {
                String time=tags.get("time");
                if(!tags.containsKey("time")||(time!=null&&Math.abs(System.currentTimeMillis()
                        -java.time.Instant.parse(time).toEpochMilli())<=300_000L)) {
                    livePrivate=true;
                    connection.clearPrivateAliasForIncoming(nick);
                }
            } catch(RuntimeException ignored) { /* Identity collection never interrupts chat. */ }
        }
        boolean pending = livePrivate && connection.beginPrivateOpen(nick);
        try {
            delegate.handle(data, prefix, command, params, tags);
        } finally {
            if (livePrivate)
                connection.ensurePrivateConversationVisible(nick);
            if (pending) connection.resolvePrivateOpen(nick);
        }
    }
}
