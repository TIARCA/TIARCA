package io.mrarm.irc.irc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import io.mrarm.chatlib.irc.CommandDisconnectHandler;
import io.mrarm.chatlib.irc.CommandHandler;
import io.mrarm.chatlib.irc.InvalidMessageException;
import io.mrarm.chatlib.irc.MessagePrefix;
import io.mrarm.chatlib.irc.ServerConnectionData;

/** Dispatches request-scoped WHOX replies into the central identity cache and archive. */
public final class WhoXAccountHandler implements CommandDisconnectHandler {

    private static final int RPL_WHOSPCRPL = 354;
    private static final int RPL_ENDOFWHO = 315;
    private static final AtomicInteger NEXT_TOKEN = new AtomicInteger(700);

    private static final int MAX_REQUESTS = 32;
    private final Map<String, Request> requests = new LinkedHashMap<>();

    /** Order fields as token, user, host, nick, flags, account, real name. */
    public static String query(String target,String token) { return "WHO "+target+" %tuhnfar,"+token; }

    @Override public Object[] getHandledCommands() {
        return new Object[] { RPL_WHOSPCRPL, RPL_ENDOFWHO };
    }

    public synchronized String begin(String channel, Runnable callback) {
        return begin(channel,callback,null);
    }

    /** Optional request-local observation sink; no historical nickname cache. */
    public synchronized String begin(String channel,Runnable callback,
                                      java.util.function.BiConsumer<String,String> observer) {
        int value = NEXT_TOKEN.getAndIncrement();
        if (value > 999) {
            NEXT_TOKEN.set(701);
            value = 700;
        }
        String token = String.valueOf(value);
        requests.put(token, new Request(channel, callback,observer));
        while (requests.size() > MAX_REQUESTS)
            requests.remove(requests.keySet().iterator().next());
        return token;
    }

    private static boolean freshServerReply(MessagePrefix sender,Map<String,String> tags) {
        if(sender==null||sender.getUser()!=null||sender.getHost()!=null||tags.containsKey("batch"))return false;
        if(!tags.containsKey("time"))return true;
        try {
            return Math.abs(System.currentTimeMillis()-java.time.Instant.parse(tags.get("time")).toEpochMilli())<=300_000L;
        } catch(RuntimeException e) {return false;}
    }

    @Override
    public void handle(ServerConnectionData connection, MessagePrefix sender, String command,
                       List<String> params, Map<String, String> tags)
            throws InvalidMessageException {
        int numeric = CommandHandler.toNumeric(command);
        if (numeric == RPL_WHOSPCRPL) {
            // WHO #channel %tuhnfar,NNN -> requester, token, user, host, nick, flags, account, real name
            if (params.size() < 7||!freshServerReply(sender,tags))return;
            String token = params.get(1);
            Request request;
            synchronized (this) {
                request=requests.get(token);
                if(request==null)return;
            }
            String ident=params.get(2),host=params.get(3),nick=params.get(4),account=params.get(6);
            String realname=params.size()>=8?params.get(7):null;
            if(ident.isEmpty()||host.isEmpty()||nick.isEmpty()||account.isEmpty())return;
            connection.getIdentityCache().note(nick,ident,host,account);
            if(realname!=null)connection.getIdentityCache().noteRealname(nick,realname);
            if(request.observer!=null)request.observer.accept(nick,account);
            io.mrarm.chatlib.irc.PassiveIdentityObserver observer = connection.getPassiveIdentityObserver();
            if (observer != null && sender != null && sender.getUser() == null && sender.getHost() == null
                    && !tags.containsKey("batch") && !tags.containsKey("time")) {
                try {
                    observer.observe(connection.getSupportList().getCaseMapping(), nick,
                            ident, host, account, null, null, null, null, null,
                            System.currentTimeMillis(),realname);
                } catch (RuntimeException ignored) { /* Passive observation must not break WHOX. */ }
            }
            return;
        }
        if (numeric == RPL_ENDOFWHO && params.size() >= 2&&freshServerReply(sender,tags)) {
            String channel = params.get(1);
            List<Runnable> callbacks = new ArrayList<>();
            synchronized (this) {
                List<String> finished = new ArrayList<>();
                for (Map.Entry<String, Request> entry : requests.entrySet()) {
                    if (entry.getValue().channel.equalsIgnoreCase(channel)) {
                        finished.add(entry.getKey());
                        if (entry.getValue().callback != null)
                            callbacks.add(entry.getValue().callback);
                    }
                }
                for (String token : finished)
                    requests.remove(token);
            }
            for (Runnable callback : callbacks)
                callback.run();
        }
    }

    @Override public synchronized void onDisconnected() {
        requests.clear();
    }

    private static final class Request {
        final String channel;
        final Runnable callback;
        final java.util.function.BiConsumer<String,String> observer;
        Request(String channel,Runnable callback,java.util.function.BiConsumer<String,String> observer) {
            this.channel=channel;this.callback=callback;this.observer=observer;
        }
    }
}
