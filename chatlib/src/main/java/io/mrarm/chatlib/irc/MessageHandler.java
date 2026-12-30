package io.mrarm.chatlib.irc;

import java.util.List;
import java.util.Map;

public class MessageHandler {

    private final ServerConnectionData connection;
    private final CommandHandlerList commandHandlerList;

    public MessageHandler(ServerConnectionData connection) {
        this.connection = connection;
        this.commandHandlerList = connection.getCommandHandlerList();
    }

    public void handleLine(String line) throws InvalidMessageException {
        if (line.length() == 0)
            return;
        IrcMessage message = new IrcMessage(line);
        dispatch(message.prefix, message.command, message.params, message.tags);
    }

    private void dispatch(MessagePrefix prefix, String command, List<String> params,
                          Map<String, String> tags) throws InvalidMessageException {
        if (prefix != null && prefix.getNick().equalsIgnoreCase(connection.getUserNick()))
            connection.setUserExtraInfo(prefix.getUser(), prefix.getHost());
        // A separately approved Mask Finder request may be collecting a
        // full WHO/WHOX result; record it even when another handler owns 354.
        connection.getWhoSnapshotCollector().noteNumeric(command, params);
        // 717/718 are informational, not another rejection. Do not consume numerics here.
        if (prefix != null && prefix.getUser() == null && prefix.getHost() == null)
            connection.getOutgoingMessages().noteNumeric(command, params);
        CommandHandler handler = commandHandlerList.findHandler(command);
        if (handler == null) {
            // WHO/WHOX can be passive, including on networks with their own 354 handler.
            switch (command) {
                case "352": case "354": case "315":
                    connection.getIdentityCache().noteNumeric(command, params);
                    observeIdentity(prefix, command, params, tags);
                    return;
                default:
                    throw new InvalidMessageException("No such command found (" + command + ")");
            }
        }
        // Cache server-observed identity before publishing IRC events to Lua.
        IrcIdentityCache identities = connection.getIdentityCache();
        if ("JOIN".equals(command) && prefix != null)
            identities.prepareJoin(prefix.getNick());
        if (prefix != null && prefix.getUser() != null && prefix.getHost() != null)
            identities.note(prefix.getNick(), prefix.getUser(), prefix.getHost(), null);
        if (prefix != null && tags.containsKey("account") &&
                ("PRIVMSG".equals(command) || "NOTICE".equals(command) ||
                        "TAGMSG".equals(command)))
            identities.note(prefix.getNick(), null, null, tags.get("account"));
        // IRCv3 extended-join: JOIN <channel> <account|*> :<realname>.
        if ("JOIN".equals(command) && prefix != null && params.size() >= 3) {
            identities.note(prefix.getNick(), null, null, params.get(1));
            identities.noteRealname(prefix.getNick(), params.get(2));
        }
        // Capture the segment before a live PRIVMSG is delivered to AutoMod.
        // Other handlers retain their existing processing order.
        boolean messageObserved="PRIVMSG".equals(command)&&params.size()>=2;
        boolean nickChange = "NICK".equals(command) && prefix != null && !params.isEmpty();
        if (messageObserved || nickChange) observeIdentity(prefix, command, params, tags);
        if (nickChange && liveObservation(tags)) {
            identities.rename(prefix.getNick(), params.get(0));
            connection.notifyPrivateNickChange(prefix.getNick(), params.get(0));
        }
        handler.handle(connection, prefix, command, params, tags);
        identities.noteNumeric(command, params);
        if (!messageObserved && !nickChange) observeIdentity(prefix, command, params, tags);
        if ("JOIN".equals(command) && !params.isEmpty()) {
            String nick = prefix == null ? connection.getUserNick() : prefix.getNick();
            for (String channel : params.get(0).split(","))
                identities.memberJoined(channel, nick);
        } else if ("PART".equals(command) && !params.isEmpty()) {
            String nick = prefix == null ? connection.getUserNick() : prefix.getNick();
            for (String channel : params.get(0).split(","))
                identities.memberLeft(channel, nick);
        } else if ("KICK".equals(command) && params.size() >= 2) {
            identities.memberLeft(params.get(0), params.get(1));
        }
        if ("QUIT".equals(command) && prefix != null)
            identities.forget(prefix.getNick());
    }

    /**
     * Only raw server-observed fields enter the persistent observer. WHOIS is
     * collected by WhoisCommandHandler at 318, not as separate 311/330 tuples.
     * Never infer an account or mask from historical nickname cache. Historical replay is ignored.
     */
    private static boolean liveObservation(Map<String, String> tags) {
        if (tags.containsKey("batch")) return false;
        if (!tags.containsKey("time")) return true;
        try {
            return Math.abs(System.currentTimeMillis() -
                    java.time.Instant.parse(tags.get("time")).toEpochMilli()) <= 300_000L;
        } catch (RuntimeException invalid) { return false; }
    }

    private void observeIdentity(MessagePrefix prefix, String command, List<String> params,
                                 Map<String, String> tags) {
        PassiveIdentityObserver observer=connection.getPassiveIdentityObserver();
        if (observer == null || prefix == null || !liveObservation(tags)) return;
        try {
            if(!observer.enabled()) return;
            long now=System.currentTimeMillis();
            IRCCaseMapping mapping=connection.getSupportList().getCaseMapping();
            if(prefix.getUser()==null && prefix.getHost()==null) {
                if("352".equals(command)&&params.size()>=6) {
                    String realname=null;
                    if(params.size()>=8) {
                        String tail=params.get(7);
                        int separator=tail.indexOf(' ');
                        if(separator>=0)realname=tail.substring(separator+1);
                    }
                    observer.observe(mapping,params.get(5),params.get(2),params.get(3),null,
                            null,null,null,null,null,now,realname);
                } else if("354".equals(command)&&(connection.getIdentityCache().acceptsWhox(params)
                        ||connection.getWhoSnapshotCollector().acceptsWhox(params)))
                    observer.observe(mapping,params.get(4),params.get(2),params.get(3),params.get(6),
                            null,null,null,null,null,now,params.size()>=8?params.get(7):null);
                return;
            }
            String n=prefix.getNick(),i=prefix.getUser(),h=prefix.getHost(),a=null;
            String realname=null;
            if(i==null||h==null) return;
            switch(command) {
                case "JOIN":
                    if(params.size()>=3) { a=params.get(1); realname=params.get(2); }
                    break;
                case "PRIVMSG": case "NOTICE": case "TAGMSG":
                    a=tags.get("account");
                    break;
                case "NICK":
                    if(params.isEmpty())return;
                    observer.observe(mapping,n,i,h,null,params.get(0),i,h,null,"NICK_CHANGE",now);
                    return;
                case "ACCOUNT":
                    if(params.isEmpty())return;
                    observer.observe(mapping,n,i,h,null,n,i,h,params.get(0),"ACCOUNT_CHANGE",now);
                    return;
                case "CHGHOST":
                    if(params.size()<2)return;
                    observer.observe(mapping,n,i,h,null,n,params.get(0),params.get(1),null,"CHGHOST",now);
                    return;
                case "PART": case "QUIT": case "KICK": case "MODE": case "TOPIC": case "AWAY":
                    break;
                default: return;
            }
            // Joining another shared channel is not a new IRC session.
            // Likewise, leaving just one of several shared channels keeps it.
            IrcIdentityCache cache=connection.getIdentityCache();
            String lifecycle=null;
            if("QUIT".equals(command))lifecycle=command;
            else if("JOIN".equals(command)&&cache.sharedChannelCount(n)==0)lifecycle=command;
            else if("PART".equals(command)) {
                int remaining=cache.sharedChannelCount(n);
                if(!params.isEmpty())for(String channel:params.get(0).split(","))
                    if(cache.hasSharedMember(channel,n))remaining--;
                if(remaining<=0)lifecycle=command;
            }
            observer.observe(mapping,n,i,h,a,null,null,null,null,lifecycle,now,realname);
        } catch(RuntimeException ignored) {
            // Invalid timestamp/observer input cannot interrupt the IRC reader.
        }
    }

}
