package io.mrarm.irc.identity;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.PassiveIdentityObserver;
import io.mrarm.chatlib.irc.ServerConnectionData;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Captures the live peer on the caller thread; resolves only on the storage worker.
 * A nick by itself never grants access to a previous owner's private messages. */
public final class PrivateHistoryRouter {
    private final Context context;
    private final ServerConnectionData data;
    private final Supplier<String> network;
    private final String server;
    private final SharedPreferences views;
    private static final class PendingSession {
        final String owner="session/"+UUID.randomUUID();
        final long generation=IdentityArchive.generation();
        boolean written;
    }
    private final Map<Object,PendingSession> pendingSessions = new java.util.WeakHashMap<>();
    private final Map<String,String> unresolved = new LinkedHashMap<>();
    private final Set<String> volatileOwners = new LinkedHashSet<>();
    private synchronized void markVolatileOwner(String owner) {
        volatileOwners.add(owner);
        while(volatileOwners.size()>128)volatileOwners.remove(volatileOwners.iterator().next());
    }

    public PrivateHistoryRouter(Context context, ServerConnectionData data, Supplier<String> network, String server) {
        this.context=context.getApplicationContext();this.data=data;this.network=network;this.server=server;
        views=this.context.getSharedPreferences("private_history_views_"+server,Context.MODE_PRIVATE);
    }

    private static final class Remembered {
        final PrivateHistoryScope scope;
        final long generation,revision;
        final Object token;
        Remembered(PrivateHistoryScope scope,long generation,long revision,Object token) {
            this.scope=scope;this.generation=generation;this.revision=revision;this.token=token;
        }
    }
    private final Map<String,Remembered> lastVerified=new LinkedHashMap<>();
    private final Map<String,Remembered> priorVerified=new LinkedHashMap<>();
    private long transport;
    public synchronized void reset() {
        // Keep only stable owners as UI routing hints across automatic reconnect.
        // Never use them to assign messages to a nickname on the new transport.
        priorVerified.values().removeIf(old -> !current(old));
        priorVerified.putAll(lastVerified);
        unresolved.clear();pendingSessions.clear();volatileOwners.clear();lastVerified.clear();transport++;
    }
    public synchronized String priorAccountOwner(String nick,IRCCaseMapping mapping) {
        Remembered old=priorVerified.get(historyKey(nick,mapping));
        if(!current(old)||(!old.scope.owner.contains("/account/")&&!old.scope.owner.contains("/identity/")))return null;
        return old.scope.owner;
    }
    private static boolean current(Remembered old) {
        return old!=null&&old.generation==IdentityArchive.generation()&&old.revision==IdentityArchive.moderationRevision();
    }

    private String historyKey(String nick,IRCCaseMapping mapping) {
        return IdentityRecognition.pack(network.get(),mapping.name(),IdentityRecognition.fold(nick,mapping));
    }

    /** Restore an open tab only after the server confirms the peer is offline. */
    public synchronized boolean restoreOfflineView(String nick) {
        String key=historyKey(nick,data.getSupportList().getCaseMapping());
        Remembered old=priorVerified.get(key);
        if(old==null && data.getIdentityCache().privateSessionToken(nick)==null) {
            return false;
        }
        if(!current(old)||lastVerified.containsKey(key)||data.getIdentityCache().privateSessionToken(nick)!=null)return false;
        lastVerified.put(key,old);
        return true;
    }

    private synchronized Remembered remembered(String key) {return lastVerified.get(key);}
    private synchronized long transport() {return transport;}
    private synchronized void remember(String key,PrivateHistoryScope result,long generation,long revision,long epoch,Object token) {
        if(epoch==transport&&generation==IdentityArchive.generation()) {
            lastVerified.put(key,new Remembered(result,generation,revision,token));
            // This is a read-only reference, never evidence for a new IRC session.
            if(!result.owner.startsWith("session/")&&!result.owner.equals(views.getString(key,null)))
                views.edit().putString(key,result.owner).apply();
        }
    }
    private static String unresolvedPrefix(String nick,IRCCaseMapping mapping) {
        return IdentityRecognition.pack(mapping.name(),IdentityRecognition.fold(nick,mapping));
    }
    public synchronized void forget(String nick) {
        if(nick==null)return;
        String prefix=unresolvedPrefix(nick,data.getSupportList().getCaseMapping());
        unresolved.keySet().removeIf(key->key.startsWith(prefix));
    }
    /** Closing a tab releases its transient routing hints, not stored history.
     * QUIT intentionally calls forget() instead, to keep the open tab readable. */
    public synchronized void closeConversation(String nick) {
        if(nick==null)return;
        forget(nick);
        pendingSessions.remove(data.getIdentityCache().privateSessionToken(nick));
        String key=historyKey(nick,data.getSupportList().getCaseMapping());
        lastVerified.remove(key);
        priorVerified.remove(key);
        views.edit().remove(key).apply();
    }
    public synchronized void renameConversation(String oldNick,String newNick) {
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        String oldKey=historyKey(oldNick,mapping),newKey=historyKey(newNick,mapping);
        String owner=views.getString(oldKey,null);
        if(owner!=null&&!oldKey.equals(newKey)) {
            SharedPreferences.Editor edit=views.edit().remove(oldKey);
            if(!views.contains(newKey))edit.putString(newKey,owner);
            edit.apply();
        }
    }
    private synchronized String fallback(String nick,IRCCaseMapping mapping,String ident,String host,String account) {
        String key=fallbackKey(nick,mapping,ident,host,account);
        return unresolved.computeIfAbsent(key,n->"session/"+UUID.randomUUID());
    }

    private static String fallbackKey(String nick,IRCCaseMapping mapping,String ident,String host,String account) {
        return unresolvedPrefix(nick,mapping)+IdentityRecognition.pack(
                ident==null?"":ident,host==null?"":host,account==null?"":account);
    }

    private synchronized PendingSession pendingSession(Object token) {
        if(token==null)return null;
        PendingSession pending=pendingSessions.get(token);
        if(pending==null||pending.generation!=IdentityArchive.generation()) {
            pending=new PendingSession();
            pendingSessions.put(token,pending);
        }
        return pending;
    }
    /** Capture only a server-confirmed rename of a currently open PVT. */
    public Runnable capturePrivateNickChange(String oldNick,String newNick) {
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        IrcIdentityCache.Identity peer=data.getIdentityCache().get(newNick);
        if(peer==null)return null;
        long at=System.currentTimeMillis(),g=IdentityArchive.generation(),epoch=transport();
        String account=peer.accountKnown?(peer.account==null?"*":peer.account):null;
        String net=network.get(), scope=liveScope(mapping,newNick,peer.ident,peer.host,account);
        if(net==null||net.isEmpty()) {
            // Until the logical network is known, keep same-session PVT continuity
            // entirely outside IEv2. Reusing the exact live mask/account tuple prevents
            // a recycled nickname from inheriting the deferred conversation.
            String oldOwner=fallback(oldNick,mapping,peer.ident,peer.host,account);
            String newKey=fallbackKey(newNick,mapping,peer.ident,peer.host,account);
            synchronized(this){unresolved.put(newKey,oldOwner);}
            return () -> { synchronized(PrivateHistoryRouter.this) {
                if(epoch!=transport||g!=IdentityArchive.generation())return;
                lastVerified.remove(historyKey(oldNick,mapping));
                priorVerified.remove(historyKey(oldNick,mapping));
            }};
        }
        IdentityRecognition.Sample before=new IdentityRecognition.Sample(net,mapping,oldNick,peer.ident,peer.host,account,at,scope);
        IdentityRecognition.Sample after=new IdentityRecognition.Sample(net,mapping,newNick,peer.ident,peer.host,account,at,scope);
        if(!before.valid()||!after.valid())return null;
        return ()->{
            synchronized (this) {
                if(epoch!=transport||g!=IdentityArchive.generation())return;
                String key=historyKey(oldNick,mapping);
                lastVerified.remove(key);
                priorVerified.remove(key);
            }
            try {
                IdentityArchive.get(context).recordLiveRecognition(
                        new IdentityRecognition.Event(before,after,IdentityRecognition.Kind.NICK_CHANGE),g);
            } catch(RuntimeException e) { Log.w("PrivateHistory","Could not record private nick change",e); }
        };
    }

    private String liveScope(IRCCaseMapping mapping,String nick,String ident,String host,String account) {
        PassiveIdentityObserver observer=data.getPassiveIdentityObserver();
        return observer instanceof IdentityCollector&&ident!=null&&host!=null?
                ((IdentityCollector)observer).liveScope(mapping,nick,ident,host,account):null;
    }

    public Supplier<PrivateHistoryScope> capture(String nick,MessageInfo message) {
        return capture(nick,message,false);
    }

    private Supplier<PrivateHistoryScope> captureColor(MessageInfo message) {
        if(!liveColorMessage(message))return null;
        MessageSenderInfo sender=message.getSender();
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        String scope=liveScope(mapping,sender.getNick(),sender.getUser(),sender.getHost(),sender.getObservedAccount());
        if(scope==null)return null;
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample sample=new IdentityRecognition.Sample(network.get(),mapping,sender.getNick(),
                sender.getUser(),sender.getHost(),sender.getObservedAccount(),System.currentTimeMillis(),scope);
        return ()->{
            try {message.setColorIdentityId(IdentityArchive.get(context).liveColorId(sample,g));}
            catch(RuntimeException ignored) { /* Display must not prevent message storage. */ }
            return null;
        };
    }

    private static boolean liveColorMessage(MessageInfo m) {
        return m!=null&&m.getOutgoingId()==null&&m.getSender()!=null&&m.getSender().hasLiveIdentityObservation()
                &&Math.abs(System.currentTimeMillis()-m.getDate().getTime())<=300_000L
                &&m.isChatMessage()&&m.getBatch()==null;
    }

    /** Called only after a fresh server-confirmed WHOIS, not when opening a local tab. */
    public Supplier<PrivateHistoryScope> captureVerifiedPeer(String nick) {
        return capture(nick,null,true);
    }

    private Supplier<PrivateHistoryScope> capture(String nick,MessageInfo message,boolean verifiedPeer) {
        if(nick==null||nick.isEmpty()||data.getSupportList().getStatusMessageChannel(nick)!=null
                ||data.getSupportList().getSupportedChannelTypes().contains(nick.charAt(0)))return captureColor(message);
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        IrcIdentityCache cache=data.getIdentityCache();
        final IrcIdentityCache.Identity peer;
        Object membership;
        synchronized(cache) {
            peer=cache.get(nick);
            membership=cache.privateSessionToken(nick);
        }
        String ident=peer==null?null:peer.ident,host=peer==null?null:peer.host;
        String account=peer!=null&&peer.accountKnown?(peer.account==null?"*":peer.account):null;
        MessageSenderInfo sender=message==null?null:message.getSender();
        if(sender!=null&&mapping.equals(nick,sender.getNick())&&sender.getUser()!=null&&sender.getHost()!=null) {
            if(!sender.getUser().equals(ident)||host==null||!sender.getHost().equalsIgnoreCase(host)) {
                if(peer!=null)membership=null;
                account=null;
            }
            ident=sender.getUser();host=sender.getHost();
            if(sender.getObservedAccount()!=null)account=sender.getObservedAccount();
        }
        // A replay can use an existing exact observation, but cannot create
        // live ownership or inherit a current target's identity for an old outgoing row.
        boolean replay=message!=null&&Math.abs(System.currentTimeMillis()-message.getDate().getTime())>300_000L;
        boolean refresh=!replay&&(verifiedPeer||(sender!=null&&mapping.equals(nick,sender.getNick())
                &&sender.getUser()!=null&&sender.getHost()!=null));
        if(replay) {
            if(sender==null||!mapping.equals(nick,sender.getNick())
                    ||sender.getUser()==null||sender.getHost()==null) {
                ident=null;host=null;account=null;
            } else {
                ident=sender.getUser();host=sender.getHost();account=sender.getObservedAccount();
            }
        }
        Object token=replay?null:membership;
        PendingSession pending=pendingSession(token);
        String fallback=pending==null?fallback(nick,mapping,ident,host,account):pending.owner;
        String scope=replay?null:liveScope(mapping,nick,ident,host,account);
        IdentityRecognition.Sample sample=new IdentityRecognition.Sample(network.get(),mapping,nick,ident,host,
                account,System.currentTimeMillis(),scope);
        long generation=IdentityArchive.generation();
        long revision=IdentityArchive.moderationRevision(),epoch=transport();
        String key=historyKey(nick,mapping);
        // Keep the last confirmed conversation visible when its peer quits.
        // This is read-only UI continuity; it never assigns new messages.
        Remembered previous=message==null?remembered(key):null;
        boolean color=liveColorMessage(message)&&mapping.equals(nick,sender.getNick());
        Supplier<PrivateHistoryScope> resolve=()->{
            try {
                if(sample.valid()&&generation==IdentityArchive.generation()) {
                    IdentityArchive archive=IdentityArchive.get(context);
                    PrivateHistoryScope result;
                    if(message!=null&&message.isChatMessage()) {
                        result=resolveForWrite(archive,sample,generation,!replay,refresh,server);
                    } else result=resolve(archive,sample,generation,!replay,refresh);
                    if(result!=null) {
                        if(color)
                            message.setColorIdentityId(result.colorId);
                        if(pending!=null&&pending.written&&epoch==transport()&&generation==IdentityArchive.generation()
                                &&token==data.getIdentityCache().privateSessionToken(nick)) {
                            Set<String> owners=new LinkedHashSet<>(result.visibleOwners);
                            owners.add(pending.owner);
                            result=new PrivateHistoryScope(result.owner,owners,result.colorId);
                        } else if(volatileOwners.contains(fallback)) {
                            Set<String> owners=new LinkedHashSet<>(result.visibleOwners);
                            owners.add(fallback);
                            result=new PrivateHistoryScope(result.owner,owners,result.colorId);
                        }
                        if(!replay)remember(key,result,generation,revision,epoch,token);
                        return result;
                    }
                }
            } catch(RuntimeException e) {
                Log.w("PrivateHistory","Identity unavailable; keeping private history isolated");
            }
            if(current(previous)&&epoch==transport()&&token==cache.privateSessionToken(nick)
                    &&(token==null?peer==null:token==previous.token))
                return previous.scope;
            // With no live peer, the saved tab points to an archive identity for
            // reading only. A recycled nick can never inherit this scope for writes.
            if(message==null&&peer==null&&token==null&&epoch==transport()
                    &&cache.privateSessionToken(nick)==null&&cache.get(nick)==null
                    &&generation==IdentityArchive.generation()) {
                try {
                    String owner=views.getString(key,null);
                    IdentityArchive archive=IdentityArchive.get(context);
                    String instance=archive.archiveInstance();
                    if(owner!=null&&!owner.startsWith("session/")
                            &&instance!=null&&owner.startsWith(instance+"/"))
                        return storedScope(archive,owner,System.currentTimeMillis());
                } catch(RuntimeException e) {Log.w("PrivateHistory","Could not restore private view",e);}
            }
            return PrivateHistoryScope.volatileSession(fallback);
        };
        if(message==null || replay)return resolve;
        return new SQLiteMessageStorageApi.CommittedHistory() {
            private PrivateHistoryScope written;
            @Override public PrivateHistoryScope get() { return written=resolve.get(); }
            @Override public void onCommitted() {
                if(written==null || !fallback.equals(written.owner))return;
                synchronized(PrivateHistoryRouter.this) {
                    boolean active=pending!=null ? pendingSessions.get(token)==pending :
                            unresolved.containsValue(fallback);
                    if(!active || epoch!=transport || generation!=IdentityArchive.generation())return;
                    // The unresolved owner and its buffered rows remain in RAM only.
                    if(pending!=null)pending.written=true;
                    markVolatileOwner(fallback);
                }
            }
        };
    }

    static PrivateHistoryScope resolve(IdentityArchive archive,IdentityRecognition.Sample sample,long generation) {
        return resolve(archive,sample,generation,true,true);
    }

    static PrivateHistoryScope resolveForWrite(IdentityArchive archive,IdentityRecognition.Sample sample,
            long generation,boolean recordIfMissing,boolean refreshExisting,String server) {
        return resolve(archive,sample,generation,recordIfMissing,refreshExisting);
    }
    static PrivateHistoryScope resolve(IdentityArchive archive,IdentityRecognition.Sample sample,long generation,
                                       boolean recordIfMissing) {
        return resolve(archive,sample,generation,recordIfMissing,recordIfMissing);
    }
    static PrivateHistoryScope resolve(IdentityArchive archive,IdentityRecognition.Sample sample,long generation,
                                       boolean recordIfMissing,boolean refreshExisting) {
        long cpu=IdentityArchive.beginCpu();
        try{synchronized(archive) {
            if(generation!=IdentityArchive.generation()||!sample.valid())return null;
            long identity=archive.findConsolidatedIdentity(sample,sample.at);
            if(identity==0&&!recordIfMissing)return null;
            if(identity==0||refreshExisting) {
                if(!archive.recordLiveRecognition(new IdentityRecognition.Event(sample),generation))return null;
                identity=archive.findConsolidatedIdentity(sample,sample.at);
                if(identity==0)return null;
            }
            return scopeForIdentity(archive,identity,generation);
        }}finally{IdentityArchive.endCpu(cpu);}
    }

    /** Reuse the exact same projection for closed histories. No WHOIS, no new observation. */
    public static PrivateHistoryScope storedScope(IdentityArchive archive,String owner,long now) {
        synchronized(archive) {
            long identity=archive.consolidatedIdentityForOwner(owner);
            if(identity>0)return scopeForIdentity(archive,identity,IdentityArchive.generation());
            if(owner!=null&&owner.startsWith("session/")&&owner.length()>8)
                return archive.withPrivateSessions(PrivateHistoryScope.volatileSession(owner));
            return null;
        }
    }

    private static PrivateHistoryScope scopeForIdentity(IdentityArchive archive,long identity,long generation) {
        String instance=archive.archiveInstance();
        if(instance==null||identity<=0||generation!=IdentityArchive.generation())return null;
        identity=archive.canonicalConsolidatedIdentity(identity);
        if(identity<=0||!archive.hasConsolidatedIdentity(identity))return null;
        String owner=instance+"/identity/"+identity;
        Set<String> read=archive.consolidatedOwnerAliases(identity);
        read.add(owner);
        long canonical=identity;
        return new PrivateHistoryScope(owner,read,canonical);
    }

    private static PrivateHistoryScope scopeForNode(IdentityArchive archive,long node,
            IdentityRecognition.Sample sample,long generation) {
        if(generation!=IdentityArchive.generation())return null;
        return scopeForIdentity(archive,node,generation);
    }

}
