package io.mrarm.irc.util;
import java.util.concurrent.ThreadPoolExecutor;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.irc.identity.IdentityRecognition;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import java.util.concurrent.atomic.AtomicLong;
import android.util.LruCache;
import java.util.List;
import android.os.SystemClock;

import android.os.Handler;
import android.os.Looper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import io.mrarm.chatlib.irc.CommandHandlerList;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.irc.WhoXAccountHandler;

/** Resolves the account names used by Simosnap's public avatar store. */
public final class SimosnapAvatarManager {

    private static final long REFRESH_INTERVAL_MS = 60_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor HISTORY_WORKER =
            new ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(),r -> {
                Thread thread=new Thread(r,"HistoricalAvatarIdentity");
                thread.setDaemon(true);
                return thread;
            });
    private static final class Resolved {
        final String account;final long at=SystemClock.elapsedRealtime();
        Resolved(String account){this.account=account;}
    }
    private static final LruCache<List<Object>,Resolved> HISTORY=new LruCache<>(2048);
    private static final AtomicLong historyHits=new AtomicLong(),
            historyReads=new AtomicLong();
    static String perf(){return "identita storiche: cache "+historyHits.get()+"; query "+historyReads.get()+"; annullate "+HISTORY_REQUESTS.cancellations();}
    private static final AvatarRequestQueue<List<Object>,String> HISTORY_REQUESTS=
            new AvatarRequestQueue<>(HISTORY_WORKER,MAIN);
    private static final int MAX_REQUEST_HISTORY = 512;
    private static final Map<String, Long> LAST_REQUEST =
            new LinkedHashMap<String, Long>(64, .75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_REQUEST_HISTORY;
                }
            };

    private SimosnapAvatarManager() { }

    public static boolean isSupported(ServerConnectionInfo connection) {
        return connection != null && isSupportedHost(connection.getServerAddress());
    }

    static boolean isSupportedHost(String address) {
        if (address == null)
            return false;
        String host = address.trim().toLowerCase(Locale.ROOT);
        return host.equals("simosnap.org") || host.endsWith(".simosnap.org") ||
                host.equals("simosnap.com") || host.endsWith(".simosnap.com");
    }

    public static String getAccount(ServerConnectionInfo connection, String nick) {
        if (!isSupported(connection) || !(connection.getApiInstance() instanceof ServerConnectionApi))
            return null;
        return observedAccount(((ServerConnectionApi) connection.getApiInstance())
                .getServerConnectionData().getIdentityCache(), nick);
    }

    /** A historical message must not inherit the avatar of a new nick occupant. */
    public static String getMessageAccount(ServerConnectionInfo connection,MessageSenderInfo sender) {
        if(sender==null||!isSupported(connection))return null;
        if(sender.getObservedAccount()!=null)return chooseAccount(null,sender.getObservedAccount());
        if(!(connection.getApiInstance() instanceof ServerConnectionApi))return null;
        return observedMessageAccount(((ServerConnectionApi)connection.getApiInstance())
                .getServerConnectionData().getIdentityCache(),sender);
    }

    /** Legacy rows without an account may consult the central historical archive
     * on a worker; explicit logout is final, and no new observations are created. */
    public static Runnable resolveHistoricalAccount(ServerConnectionInfo connection,
            io.mrarm.chatlib.dto.MessageInfo message,java.util.function.Consumer<String> callback) {
        MessageSenderInfo sender=message.getSender();
        if(sender==null||sender.getObservedAccount()!=null||sender.getUser()==null||sender.getHost()==null
                ||!isSupported(connection)||!(connection.getApiInstance() instanceof ServerConnectionApi))return ()->{};
        android.content.Context context=connection.getConnectionManager().getContext();
        io.mrarm.chatlib.irc.IRCCaseMapping mapping=((ServerConnectionApi)connection.getApiInstance())
                .getServerConnectionData().getSupportList().getCaseMapping();
        IdentityRecognition.Sample sample=new IdentityRecognition.Sample(
                connection.getIdentityArchiveNetwork(),mapping,sender.getNick(),sender.getUser(),sender.getHost(),
                null,message.getDate().getTime());
        long generation=IdentityArchive.generation();
        long revision=IdentityArchive.moderationRevision();
        List<Object> key=java.util.Arrays.asList(connection.getIdentityArchiveNetwork(),mapping,
                sender.getNick(),sender.getUser(),sender.getHost(),message.getDate().getTime(),generation,revision);
        if(sample.at<System.currentTimeMillis()-IdentityArchiveSettings.retentionDays(context)*86400000L)return ()->{};
        Resolved cached=HISTORY.get(key);
        if(cached!=null&&SystemClock.elapsedRealtime()-cached.at<(cached.account==null?15000:60000)){
            historyHits.incrementAndGet();
            if(cached.account!=null&&generation==IdentityArchive.generation()&&revision==IdentityArchive.moderationRevision())
                callback.accept(cached.account);
            return ()->{};
        }
        return HISTORY_REQUESTS.request(key,new Object(),cancelled->{
            if(cancelled.getAsBoolean())return null;
            historyReads.incrementAndGet();
            String account=IdentityArchive.get(context).historicalAvatarAccount(sample);
            if(generation==IdentityArchive.generation()&&revision==IdentityArchive.moderationRevision())
                HISTORY.put(key,new Resolved(account));
            return account;
        },account->{
            if(account!=null&&generation==IdentityArchive.generation()
                    &&revision==IdentityArchive.moderationRevision())
                callback.accept(account);
        });
    }

    static String observedMessageAccount(IrcIdentityCache cache,MessageSenderInfo sender) {
        String observed=sender.getObservedAccount();
        if(observed!=null)return chooseAccount(null,observed);
        if(!sender.hasLiveIdentityObservation())return null;
        IrcIdentityCache.Identity live=cache.get(sender.getNick());
        if(live==null||!live.accountKnown||sender.getUser()==null||sender.getHost()==null
                ||!sender.getUser().equals(live.ident)||!sender.getHost().equalsIgnoreCase(live.host))return null;
        return live.account;
    }

    static String observedAccount(IrcIdentityCache cache,String nick) {
        IrcIdentityCache.Identity identity=cache.get(nick);
        return identity!=null&&identity.accountKnown?identity.account:null;
    }

    /**
     * Prefers the account reported by WHOIS, but falls back to the account already learned via
     * WHOX. This keeps avatar resolution stable on servers that omit RPL_WHOISACCOUNT for some
     * users while their channel WHOX data is still available.
     */
    public static String resolveAccount(ServerConnectionInfo connection, String nick,
                                        String whoisAccount) {
        if (!isSupported(connection))
            return null;
        // WHOIS numerics are already ingested into the live identity cache by chatlib.
        return chooseAccount(getAccount(connection, nick), whoisAccount);
    }

    static String chooseAccount(String knownAccount, String whoisAccount) {
        if (whoisAccount != null && !whoisAccount.trim().isEmpty())
            return "*".equals(whoisAccount)||"0".equals(whoisAccount)?null:whoisAccount;
        return knownAccount;
    }

    public static void requestChannelAccounts(ServerConnectionInfo connection, String channel,
                                              Runnable callback) {
        if (!isSupported(connection) || channel == null ||
                !(connection.getApiInstance() instanceof IRCConnection))
            return;
        String key = connection.getUUID() + "\n" + channel.toLowerCase(Locale.ROOT);
        long now = SystemClock.elapsedRealtime();
        synchronized (LAST_REQUEST) {
            Long last = LAST_REQUEST.get(key);
            if (last != null && now - last < REFRESH_INTERVAL_MS)
                return;
            LAST_REQUEST.put(key, now);
        }
        WhoXAccountHandler handler = getHandler(connection, true);
        if (handler == null)
            return;
        String token = handler.begin(channel, () -> {
            if (callback != null)
                MAIN.post(callback);
        });
        ((IRCConnection) connection.getApiInstance()).sendCommandRaw(
                WhoXAccountHandler.query(channel,token), null, null);
    }

    private static WhoXAccountHandler getHandler(ServerConnectionInfo connection,
                                                 boolean create) {
        if (connection == null || !(connection.getApiInstance() instanceof IRCConnection))
            return null;
        CommandHandlerList handlers = ((IRCConnection) connection.getApiInstance())
                .getServerConnectionData().getCommandHandlerList();
        WhoXAccountHandler handler = handlers.getHandler(WhoXAccountHandler.class);
        if (handler == null && create) {
            handler = new WhoXAccountHandler();
            handlers.registerHandler(handler);
        }
        return handler;
    }
}
