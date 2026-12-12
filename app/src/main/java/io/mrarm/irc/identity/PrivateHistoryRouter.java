package io.mrarm.irc.identity;

import android.content.Context;
import android.util.Log;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.PassiveIdentityObserver;
import io.mrarm.chatlib.irc.ServerConnectionData;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Captures the live peer on the caller thread; resolves only on the storage worker.
 * A nick by itself never grants access to a previous owner's private messages. */
public final class PrivateHistoryRouter {
    private static final int LIMIT = 64;
    private final Context context;
    private final ServerConnectionData data;
    private final Supplier<String> network;
    private final Map<String,String> unresolved = new LinkedHashMap<String,String>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,String> e) { return size()>512; }
    };

    public PrivateHistoryRouter(Context context, ServerConnectionData data, Supplier<String> network) {
        this.context=context.getApplicationContext();this.data=data;this.network=network;
    }

    private static final class Remembered {
        final PrivateHistoryScope scope;
        final long generation,revision;
        Remembered(PrivateHistoryScope scope,long generation,long revision) {
            this.scope=scope;this.generation=generation;this.revision=revision;
        }
    }
    private final Map<String,Remembered> lastVerified=new LinkedHashMap<String,Remembered>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Remembered> e) {return size()>512;}
    };
    private final Map<String,Remembered> priorVerified=new LinkedHashMap<String,Remembered>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Remembered> e) {return size()>512;}
    };
    private long transport;
    public synchronized void reset() {
        // Keep only stable owners as UI routing hints across automatic reconnect.
        // Never use them to assign messages to a nickname on the new transport.
        priorVerified.putAll(lastVerified);
        unresolved.clear();lastVerified.clear();transport++;
    }
    public synchronized String priorAccountOwner(String nick,IRCCaseMapping mapping) {
        Remembered old=priorVerified.get(IdentityRecognition.fold(nick,mapping));
        if(old==null||old.generation!=IdentityArchive.generation()
                ||old.revision!=IdentityArchive.moderationRevision()||!old.scope.owner.contains("/account/"))return null;
        return old.scope.owner;
    }
    private synchronized Remembered remembered(String key) {return lastVerified.get(key);}
    private synchronized long transport() {return transport;}
    private synchronized void remember(String key,PrivateHistoryScope result,long generation,long revision,long epoch) {
        if(epoch==transport&&generation==IdentityArchive.generation())
            lastVerified.put(key,new Remembered(result,generation,revision));
    }
    private static String unresolvedPrefix(String nick,IRCCaseMapping mapping) {
        return IdentityRecognition.pack(mapping.name(),IdentityRecognition.fold(nick,mapping));
    }
    public synchronized void forget(String nick) {
        if(nick==null)return;
        String prefix=unresolvedPrefix(nick,data.getSupportList().getCaseMapping());
        unresolved.keySet().removeIf(key->key.startsWith(prefix));
    }
    private synchronized String fallback(String nick,IRCCaseMapping mapping,String ident,String host,String account) {
        String key=unresolvedPrefix(nick,mapping)+IdentityRecognition.pack(
                ident==null?"":ident,host==null?"":host,account==null?"":account);
        return unresolved.computeIfAbsent(key,n->"session/"+UUID.randomUUID());
    }

    /** Capture only a server-confirmed rename of a currently open PVT. */
    public Runnable capturePrivateNickChange(String oldNick,String newNick) {
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        IrcIdentityCache.Identity peer=data.getIdentityCache().get(newNick);
        if(peer==null)peer=data.getIdentityCache().get(oldNick);
        if(peer==null)return null;
        long at=System.currentTimeMillis(),g=IdentityArchive.generation(),epoch=transport();
        String account=peer.accountKnown?(peer.account==null?"*":peer.account):null;
        String net=network.get();
        IdentityRecognition.Sample before=new IdentityRecognition.Sample(net,mapping,oldNick,peer.ident,peer.host,account,at,null);
        IdentityRecognition.Sample after=new IdentityRecognition.Sample(net,mapping,newNick,peer.ident,peer.host,account,at,null);
        if(!before.valid()||!after.valid())return null;
        return ()->{
            if(epoch!=transport()||g!=IdentityArchive.generation())return;
            try {
                IdentityArchive.get(context).recordPrivateRecognition(
                        new IdentityRecognition.Event(before,after,IdentityRecognition.Kind.NICK_CHANGE),g);
            } catch(RuntimeException e) { Log.w("PrivateHistory","Could not record private nick change",e); }
        };
    }

    public Supplier<PrivateHistoryScope> capture(String nick,MessageInfo message) {
        return capture(nick,message,false);
    }

    /** Called only after a fresh server-confirmed WHOIS, not when opening a local tab. */
    public Supplier<PrivateHistoryScope> captureVerifiedPeer(String nick) {
        return capture(nick,null,true);
    }

    private Supplier<PrivateHistoryScope> capture(String nick,MessageInfo message,boolean verifiedPeer) {
        if(nick==null||nick.isEmpty()||data.getSupportList().getStatusMessageChannel(nick)!=null
                ||data.getSupportList().getSupportedChannelTypes().contains(nick.charAt(0)))return null;
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        IrcIdentityCache.Identity peer=data.getIdentityCache().get(nick);
        String ident=peer==null?null:peer.ident,host=peer==null?null:peer.host;
        String account=peer!=null&&peer.accountKnown?(peer.account==null?"*":peer.account):null;
        MessageSenderInfo sender=message==null?null:message.getSender();
        if(sender!=null&&mapping.equals(nick,sender.getNick())&&sender.getUser()!=null&&sender.getHost()!=null) {
            if(!sender.getUser().equals(ident)||host==null||!sender.getHost().equalsIgnoreCase(host))account=null;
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
        String fallback=fallback(nick,mapping,ident,host,account);
        PassiveIdentityObserver observer=data.getPassiveIdentityObserver();
        String scope=!replay&&observer instanceof IdentityCollector&&ident!=null&&host!=null?
                ((IdentityCollector)observer).liveScope(mapping,nick,ident,host,account):null;
        IdentityRecognition.Sample sample=new IdentityRecognition.Sample(network.get(),mapping,nick,ident,host,
                account,System.currentTimeMillis(),scope);
        long generation=IdentityArchive.generation();
        long revision=IdentityArchive.moderationRevision(),epoch=transport();
        String key=IdentityRecognition.fold(nick,mapping);
        // Keep the last confirmed conversation visible when its peer quits.
        // This is read-only UI continuity; it never assigns new messages.
        Remembered previous=message==null&&!sample.valid()?remembered(key):null;
        return ()->{
            try {
                if(sample.valid()&&generation==IdentityArchive.generation()) {
                    PrivateHistoryScope result=resolve(IdentityArchive.get(context),sample,generation,!replay,refresh);
                    if(result!=null) {
                        if(!replay)remember(key,result,generation,revision,epoch);
                        return result;
                    }
                }
            } catch(RuntimeException e) {
                Log.w("PrivateHistory","Identity unavailable; keeping private history isolated");
            }
            if(previous!=null&&previous.generation==IdentityArchive.generation()
                    &&previous.revision==IdentityArchive.moderationRevision()&&epoch==transport())
                return previous.scope;
            return new PrivateHistoryScope(fallback);
        };
    }

    /** Uses the same exact observation and active evidence graph as the archive.
     * Weak network/provider keys alone cannot authorize disclosure of PVTs.
     * A truncated graph is not used to link other owners. */
    static PrivateHistoryScope resolve(IdentityArchive archive,IdentityRecognition.Sample sample,long generation) {
        return resolve(archive,sample,generation,true,true);
    }
    static PrivateHistoryScope resolve(IdentityArchive archive,IdentityRecognition.Sample sample,long generation,
                                       boolean recordIfMissing) {
        return resolve(archive,sample,generation,recordIfMissing,recordIfMissing);
    }
    static PrivateHistoryScope resolve(IdentityArchive archive,IdentityRecognition.Sample sample,long generation,
                                       boolean recordIfMissing,boolean refreshExisting) {
        synchronized(archive) {
            if(generation!=IdentityArchive.generation()||!sample.valid())return null;
            long node=archive.findObservationNode(sample);
            if(node==0&&!recordIfMissing)return null;
            if(node==0||refreshExisting) {
                if(!archive.recordPrivateRecognition(new IdentityRecognition.Event(sample),generation))return null;
                node=archive.findObservationNode(sample);
                if(node==0)return null;
            }
            return scopeForNode(archive,node,sample,generation);
        }
    }

    /** Reuse the exact same projection for closed histories. No WHOIS, no new observation. */
    public static PrivateHistoryScope storedScope(IdentityArchive archive,String owner,long now) {
        synchronized(archive) {
            String instance=archive.archiveInstance();
            if(instance==null||owner==null||!owner.startsWith(instance+"/node/"))
                return new PrivateHistoryScope(owner);
            try {
                long node=Long.parseLong(owner.substring((instance+"/node/").length()));
                IdentityRecognition.Sample sample=archive.storedPrivateSample(node,now);
                if(sample!=null) {
                    PrivateHistoryScope scope=scopeForNode(archive,node,sample,IdentityArchive.generation());
                    if(scope!=null)return scope;
                }
            } catch(NumberFormatException ignored) {}
            return new PrivateHistoryScope(owner);
        }
    }

    private static PrivateHistoryScope scopeForNode(IdentityArchive archive,long node,
            IdentityRecognition.Sample sample,long generation) {
            String instance=archive.archiveInstance();
            if(instance==null)return null;
            String nodeOwner=instance+"/node/"+node;
            String currentAccount=IdentityRecognition.authenticated(sample.account)?
                    IdentityRecognition.fold(sample.account,sample.mapping):"";
            String owner=nodeOwner;
            IdentityArchive.MembershipPage membership=archive.inspectMemberships(node,sample.at,LIMIT);
            if(!currentAccount.isEmpty()&&membership.complete) {
                for(IdentityArchive.Membership m:membership.rows) {
                    if(m.blocked||m.other!=0||!"ACCOUNT".equals(m.kind))continue;
                    for(IdentityRecognition.Key key:IdentityRecognition.keys(sample)) {
                        if(key.kind!=IdentityRecognition.Kind.ACCOUNT||!key.value.equals(m.key))continue;
                        IdentityArchive.AccountAnchor anchor=archive.findAccountAnchor(sample.network,sample.mapping,sample.account);
                        if(anchor!=null)owner=instance+"/account/"+anchor.id;
                    }
                }
            }
            Set<String> read=new LinkedHashSet<>();
            read.add(nodeOwner);
            IdentityArchive.Candidates graph=archive.related(node,sample.at,LIMIT);
            if(graph.complete) {
                Set<Long> reached=new LinkedHashSet<>();reached.add(node);
                boolean changed=true;
                while(changed) {
                    changed=false;
                    for(IdentityArchive.Evidence edge:graph.evidence) {
                        if(!strong(edge.kind))continue;
                        long next=reached.contains(edge.from)?edge.to:reached.contains(edge.to)?edge.from:0;
                        if(next<=0||reached.contains(next))continue;
                        IdentityArchive.Snapshot snap=archive.readIdentity(next);
                        if(snap==null||!snap.complete||!sample.network.equals(snap.network))continue;
                        boolean compatible=true;
                        for(IdentityArchive.Mask mask:snap.masks) {
                            if(IdentityRecognition.authenticated(mask.account)
                                    &&!IdentityRecognition.fold(mask.account,sample.mapping).equals(currentAccount)) {
                                compatible=false;break;
                            }
                        }
                        if(compatible)changed|=reached.add(next);
                    }
                }
                for(long id:reached)read.add(instance+"/node/"+id);
            }
            if(generation!=IdentityArchive.generation())return null;
            return new PrivateHistoryScope(owner,read);
    }

    private static boolean strong(String kind) {
        return "ACCOUNT".equals(kind)||"NICK_CHANGE".equals(kind)
                ||"CHGHOST".equals(kind)||"HOST_IDENT".equals(kind);
    }
}
