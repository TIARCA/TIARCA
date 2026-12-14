package io.mrarm.chatlib.irc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MessageHandler {

    private ServerConnectionData connection;
    private CommandHandlerList commandHandlerList;

    public MessageHandler(ServerConnectionData connection) {
        this.connection = connection;
        this.commandHandlerList = connection.getCommandHandlerList();
    }

    public void handleLine(String line) throws InvalidMessageException {
        if (line.length() == 0)
            return;
        Map<String, String> tags = new HashMap<>();
        if (line.charAt(0) == '@') {
            // ircv3 tags
            int tagsEndI = line.indexOf(' ');
            if (tagsEndI < 0)
                throw new InvalidMessageException();
            String[] rawTags = line.substring(1, tagsEndI).split(";");
            line = line.substring(tagsEndI + 1);
            int vi;
            for (String tag : rawTags) {
                vi = tag.indexOf('=');
                if (vi == -1)
                    tags.put(tag, null);
                else
                    tags.put(tag.substring(0, vi), unescapeMessageTag(tag.substring(vi + 1)));
            }
        }
        MessagePrefix prefix = null;
        int prefixEndI = -1;
        if (line.startsWith(":")) {
            prefixEndI = line.indexOf(' ');
            if (prefixEndI == -1)
                throw new InvalidMessageException();
            prefix = new MessagePrefix(line.substring(1, prefixEndI));
            if (prefix.getNick().equalsIgnoreCase(connection.getUserNick())) {
                connection.setUserExtraInfo(prefix.getUser(), prefix.getHost());
            }
        }
        int commandEndI = line.indexOf(' ', prefixEndI + 1);
        String command;
        List<String> params;
        if (commandEndI == -1) {
            command = line.substring(prefixEndI + 1);
            params = new ArrayList<>();
        } else {
            command = line.substring(prefixEndI + 1, commandEndI);
            String paramsRaw = line.substring(commandEndI + 1);
            params = parseParams(paramsRaw);
        }
        // A separately approved Mask Finder request may be collecting a
        // full WHO/WHOX result; record it even when another handler owns 354.
        connection.getWhoSnapshotCollector().noteNumeric(command, params);
        // 717/718 are informational, not another rejection. Do not consume numerics here.
        if (prefix != null && prefix.getUser() == null && prefix.getHost() == null)
            connection.getOutgoingMessages().noteNumeric(command, params);
        CommandHandler handler;
        try {
            handler = commandHandlerList.getHandlerFor(command);
        } catch (InvalidMessageException missing) {
            // WHO 352, WHOX 354 and end-of-WHO 315 may not have a registered
            // handler on this network. They are legitimate, passive numerics.
            // Do not register a competing 354 handler: Simosnap already has one.
            if ("352".equals(command) || "354".equals(command) || "315".equals(command)) {
                connection.getIdentityCache().noteNumeric(command, params);
                observeIdentity(prefix, command, params, tags);
                return;
            }
            throw missing;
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
                if("352".equals(command)&&params.size()>=6)
                    observer.observe(mapping,params.get(5),params.get(2),params.get(3),null,
                            null,null,null,null,null,now);
                else if("354".equals(command)&&connection.getIdentityCache().acceptsWhox(params))
                    observer.observe(mapping,params.get(4),params.get(2),params.get(3),params.get(6),
                            null,null,null,null,null,now);
                return;
            }
            String n=prefix.getNick(),i=prefix.getUser(),h=prefix.getHost(),a=null;
            if(i==null||h==null) return;
            switch(command) {
                case "JOIN":
                    if(params.size()>=3) a=params.get(1);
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
            observer.observe(mapping,n,i,h,a,null,null,null,null,lifecycle,now);
        } catch(RuntimeException ignored) {
            // Invalid timestamp/observer input cannot interrupt the IRC reader.
        }
    }

    private List<String> parseParams(String paramsRaw) {
        List<String> params = new ArrayList<>();
        int i = 0;
        while (true) {
            if (i < paramsRaw.length() && paramsRaw.charAt(i) == ':') {
                params.add(paramsRaw.substring(i + 1));
                break;
            }
            int j = paramsRaw.indexOf(' ', i);
            if (j == -1) {
                params.add(paramsRaw.substring(i));
                break;
            } else {
                params.add(paramsRaw.substring(i, j));
            }
            i = j + 1;
        }
        return params;
    }

    private String unescapeMessageTag(String text) {
        StringBuilder outpBuilder = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                // IRCv3: a trailing escape with no following character is ignored.
                if (++i == text.length())
                    break;
                int cc = text.charAt(i);
                switch (cc) {
                    case ':':
                        outpBuilder.append(';');
                        break;
                    case 's':
                        outpBuilder.append(' ');
                        break;
                    case '\\':
                        outpBuilder.append('\\');
                        break;
                    case 'r':
                        outpBuilder.append('\r');
                        break;
                    case 'n':
                        outpBuilder.append('\n');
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

}
