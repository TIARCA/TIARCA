package io.mrarm.irc.util;
import java.util.concurrent.ThreadPoolExecutor;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import android.content.Context;
import java.util.Arrays;
import java.util.function.Consumer;
import io.mrarm.irc.identity.IdentityRecognition;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import java.util.concurrent.atomic.AtomicLong;
import android.util.LruCache;
import java.util.List;
import android.os.SystemClock;

import android.os.Handler;
import android.os.Looper;

import java.util.Locale;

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
        final String[] value;final long at=SystemClock.elapsedRealtime();
        Resolved(String[] value){this.value=value;}
    }
    private static final LruCache<List<Object>,Resolved> HISTORY=new LruCache<>(2048);
    private static final AtomicLong historyHits=new AtomicLong(),
            historyReads=new AtomicLong();
    static String perf(){return "identita storiche: cache "+historyHits.get()+"; query "+historyReads.get()+"; annullate "+HISTORY_REQUESTS.cancellations();}
    private static final AvatarRequestQueue<List<Object>,String[]> HISTORY_REQUESTS=
            new AvatarRequestQueue<>(HISTORY_WORKER,MAIN);
    private static final LruCache<String,Long> LAST_REQUEST=new LruCache<>(512);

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

    public static Runnable resolveAppearance(ServerConnectionInfo connection,MessageInfo message,Consumer<String[]> callback){
        MessageSenderInfo sender=message.getSender();
        if(sender==null||message.getOutgoingId()!=null||sender.getUser()==null||sender.getHost()==null
                ||!(connection.getApiInstance() instanceof ServerConnectionApi))return ()->{};
        Context context=connection.getConnectionManager().getContext();
        IRCCaseMapping mapping=((ServerConnectionApi)connection.getApiInstance())
                .getServerConnectionData().getSupportList().getCaseMapping();
        long at=message.getDate().getTime(),start=at-at%30000;
        IdentityRecognition.Sample s=new IdentityRecognition.Sample(connection.getIdentityArchiveNetwork(),
                mapping,sender.getNick(),sender.getUser(),sender.getHost(),sender.getObservedAccount(),at);
        long g=IdentityArchive.generation(),r=IdentityArchive.moderationRevision();
        int days=IdentityArchiveSettings.retentionDays(context);
        if(at<System.currentTimeMillis()-days*86400000L)return ()->{};
        List<Object> range=Arrays.asList(s.network,mapping,s.nick,s.ident,s.host,s.account,start,g,r,days,true);
        List<Object> key=Arrays.asList(range,at);
        Resolved cached=lookup(range,key);
        if(cached!=null){callback.accept(cached.value);return ()->{};}
        return HISTORY_REQUESTS.request(key,new Object(),cancelled->{
            if(cancelled.getAsBoolean())return null;
            Resolved hit=lookup(range,key);
            if(hit!=null)return hit.value;
            IdentityArchive archive=IdentityArchive.get(context);
            String[] value=null;
            if(start+29999<System.currentTimeMillis()){
                historyReads.incrementAndGet();value=archive.historicalAppearance(s,start,start+29999);
            }
            if(value!=null)HISTORY.put(range,new Resolved(value));
            else{
                historyReads.incrementAndGet();value=archive.historicalAppearance(s,at,at);
                HISTORY.put(key,new Resolved(value));
            }
            return value;
        },value->{
            if(g==IdentityArchive.generation()&&r==IdentityArchive.moderationRevision()
                    &&days==IdentityArchiveSettings.retentionDays(context))callback.accept(value);
        });
    }

    private static Resolved lookup(List<Object> range,List<Object> key){
        Resolved hit=HISTORY.get(range);
        if(hit==null||SystemClock.elapsedRealtime()-hit.at>=60000)hit=HISTORY.get(key);
        if(hit==null||SystemClock.elapsedRealtime()-hit.at>=(hit.value==null?15000:60000))return null;
        historyHits.incrementAndGet();return hit;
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
        CommandHandlerList handlers=((IRCConnection)connection.getApiInstance())
                .getServerConnectionData().getCommandHandlerList();
        WhoXAccountHandler handler=handlers.getHandler(WhoXAccountHandler.class);
        if(handler==null){handler=new WhoXAccountHandler();handlers.registerHandler(handler);}
        String token = handler.begin(channel, () -> {
            if (callback != null)
                MAIN.post(callback);
        });
        ((IRCConnection) connection.getApiInstance()).sendCommandRaw(
                WhoXAccountHandler.query(channel,token), null, null);
    }


}
