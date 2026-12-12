package io.mrarm.irc.identity;

import android.content.Context;
import android.util.Log;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.PassiveIdentityObserver;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One serial, batched writer across networks and connections. No database access
 * from IRC callbacks, no message text and no automatic WHO requests.
 */
public final class IdentityCollector implements PassiveIdentityObserver {
    private static final int RECENT_LIMIT=4096, BATCH=128;
    private static final long REFRESH_MS=60_000L;
    private static IdentityCollector instance;
    private static final java.util.concurrent.ScheduledExecutorService executor =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "IdentityArchive");
                thread.setDaemon(true);
                return thread;
            });
    private final Context context;
    private final String network;
    private final Writer writer;
    private final IrcIdentityCache liveCache;
    private long nextScopePrune;
    private final String transport = java.util.UUID.randomUUID().toString();
    private long serial, scopeGeneration=-1;
    private static final class Session {
        final String scope,ident,host;
        final IRCCaseMapping mapping;
        String nick,authenticated="";
        Session(String scope,IRCCaseMapping mapping,String nick,String ident,String host) {
            this.scope=scope;this.mapping=mapping;this.nick=nick;this.ident=ident;this.host=host;
        }
        boolean matches(IRCCaseMapping m,String i,String h) {
            return mapping==m&&ident.equals(i)&&host.equalsIgnoreCase(h);
        }
    }
    private final Map<String,Session> scopes=new java.util.HashMap<>();
    IdentityCollector(Context context,String network,Writer writer,IrcIdentityCache liveCache) {
        this.context=context;this.network=network;this.writer=writer;this.liveCache=liveCache;
    }

    // Keep sessions while their live roster/cache evidence exists, not until
    // an unrelated count is reached. The observer is recreated per transport.
    synchronized void pruneScopes() {
        if(liveCache!=null)scopes.values().removeIf(s->!liveCache.hasLiveObservation(s.nick));
    }
    private static synchronized Writer shared(Context context) {
        Context app=context.getApplicationContext();
        if(instance==null||instance.context!=app)
            instance=new IdentityCollector(app,"",new Writer(app),null);
        return instance.writer;
    }
    public static PassiveIdentityObserver forEndpoint(Context context,String host,int port,IrcIdentityCache cache) {
        Context app=context.getApplicationContext();
        return new IdentityCollector(app,IdentityRecognition.network(host,port),shared(app),cache);
    }
    @Override public boolean enabled() {
        return !network.isEmpty() && IdentityArchiveSettings.isEnabled(context);
    }

    private String nickKey(IRCCaseMapping mapping,String nick) {
        return mapping.name()+":"+(nick==null?"":IdentityRecognition.fold(nick,mapping));
    }
    private Session fresh(IRCCaseMapping mapping,String nick,String ident,String host) {
        return new Session(transport+":"+(++serial),mapping,nick,ident,host);
    }
    private boolean authenticated(String account) {
        return account!=null&&IdentityRecognition.authenticated(account);
    }
    private boolean conflict(Session s,String account) {
        return authenticated(account)&&!s.authenticated.isEmpty()
                &&!s.authenticated.equals(IdentityRecognition.fold(account,s.mapping));
    }
    private void noteAccount(Session s,String account) {
        if(authenticated(account))s.authenticated=IdentityRecognition.fold(account,s.mapping);
    }

    /** Immutable token captured from the same parsed live message, not a later
     * historical nickname lookup. The parser observes PRIVMSG before dispatch. */
    public synchronized String liveScope(IRCCaseMapping mapping,String nick,String ident,String host,String account) {
        if(!enabled()||scopeGeneration!=IdentityArchive.generation()||mapping==null)return null;
        Session s=scopes.get(nickKey(mapping,nick));
        return s!=null&&s.matches(mapping,ident,host)&&!conflict(s,account)?s.scope:null;
    }

    @Override public synchronized void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                                  String newNick,String newIdent,String newHost,String newAccount,
                                  String transition,long receivedAt) {
        long g=IdentityArchive.generation();
        if(!enabled())return;
        if(scopeGeneration!=g) {scopes.clear();scopeGeneration=g;nextScopePrune=0;}
        long clock=android.os.SystemClock.elapsedRealtime();
        if(clock>=nextScopePrune) {pruneScopes();nextScopePrune=clock+REFRESH_MS;}
        if(mapping==null)mapping=IRCCaseMapping.RFC1459;
        IdentityRecognition.Sample raw=new IdentityRecognition.Sample(network,mapping,nick,ident,host,account,receivedAt);
        if(!raw.valid()) {
            if(raw.accountObservation())writer.offer(new IdentityRecognition.Event(raw),g);
            return;
        }
        String key=nickKey(mapping,nick);
        Session session=scopes.get(key);
        // A live scope helps observed NICK continuity, but never changes
        // the persistent technical-mask key. No account is inferred as live.
        if(session==null||"JOIN".equals(transition)||!session.matches(mapping,raw.ident,raw.host)
                ||conflict(session,raw.account)) {
            session=fresh(mapping,raw.nick,raw.ident,raw.host);scopes.put(key,session);
        }
        noteAccount(session,raw.account);
        IdentityRecognition.Sample before=new IdentityRecognition.Sample(network,mapping,nick,ident,host,account,receivedAt,session.scope);
        IdentityRecognition.Event event;
        if(newNick!=null&&transition!=null) {
            IdentityRecognition.Sample next=new IdentityRecognition.Sample(network,mapping,newNick,newIdent,newHost,newAccount,receivedAt);
            if(!next.valid())return;
            Session afterSession=session;
            if(!session.matches(mapping,next.ident,next.host)||conflict(session,next.account)) {
                afterSession=fresh(mapping,next.nick,next.ident,next.host);
            }
            noteAccount(afterSession,next.account);
            afterSession.nick=next.nick;
            scopes.remove(key);
            scopes.put(nickKey(mapping,newNick),afterSession);
            IdentityRecognition.Sample after=new IdentityRecognition.Sample(network,mapping,newNick,newIdent,newHost,newAccount,
                    receivedAt,afterSession.scope);
            event=new IdentityRecognition.Event(before,after,IdentityRecognition.Kind.valueOf(transition));
        } else {
            event=new IdentityRecognition.Event(before);
            if("QUIT".equals(transition)||"PART".equals(transition))scopes.remove(key);
        }
        writer.offer(event,g);
    }
    private static final class Pending {
        final IdentityRecognition.Event event;
        final long generation;
        Pending(IdentityRecognition.Event event,long generation) {this.event=event;this.generation=generation;}
    }
    static final class Writer {
        private final Context context;
        private final ArrayDeque<Pending> queue=new ArrayDeque<>();
        private final LinkedHashMap<String,Long> recent=new LinkedHashMap<String,Long>(64,.75f,true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String,Long> eldest) {
                return size()>RECENT_LIMIT;
            }
        };
        private long generation=-1;
        private long retryDelay=1000;
        private long offered,accepted,deduplicated,invalidated,written,failed,batches;
        private long writeNanos,maxWriteNanos,lastReport;
        private int queuePeak;
        private boolean running;
        private final java.util.function.BiConsumer<Runnable,Long> scheduler;
        private final java.util.function.BiFunction<List<IdentityRecognition.Event>,Long,Boolean> sink;
        Writer(Context context){
            this(context,(task,delay)->executor.schedule(task,delay,java.util.concurrent.TimeUnit.MILLISECONDS),
                    (events,g)->IdentityArchive.get(context).recordRecognitionBatch(events,g));
        }
        Writer(Context context,java.util.function.BiConsumer<Runnable,Long> scheduler,
                java.util.function.BiFunction<List<IdentityRecognition.Event>,Long,Boolean> sink) {
            this.context=context;this.scheduler=scheduler;this.sink=sink;
        }

        synchronized void offer(IdentityRecognition.Event event,long g) {
            offered++;
            if(g!=IdentityArchive.generation()) {invalidated++;return;}
            if(generation!=g) {
                invalidated+=queue.size();queue.clear();recent.clear();generation=g;retryDelay=1000;
            }
            String key=event.before.tuple()+"/"+event.before.sessionScope;
            if(event.after==null) {
                Long last=recent.get(key);
                if(last!=null&&event.before.at>=last&&event.before.at-last<REFRESH_MS) {
                    deduplicated++;return;
                }
            }
            // Batch size limits transaction work, not the number of distinct
            // observations admitted. The existing tuple/time deduplication
            // suppresses repeated traffic without evicting unique events.
            recent.put(key,event.before.at);
            if(event.after!=null)recent.put(event.after.tuple()+"/"+event.after.sessionScope,event.after.at);
            queue.addLast(new Pending(event,g));
            accepted++;
            queuePeak=Math.max(queuePeak,queue.size());
            if(!running) {
                running=true;
                scheduler.accept(this::drain,200L);
            }
        }

        private void drain() {
            while(true) {
                List<IdentityRecognition.Event> batch=new ArrayList<>(BATCH);
                long g;
                synchronized(this) {
                    if(queue.isEmpty()) {running=false;return;}
                    g=queue.peekFirst().generation;
                    while(batch.size()<BATCH&&!queue.isEmpty()&&queue.peekFirst().generation==g)
                        batch.add(queue.removeFirst().event);
                }
                long start=android.os.SystemClock.elapsedRealtimeNanos();
                int outcome=0;
                try {
                    if(sink.apply(batch,g)) outcome=1;
                    else discardRecent(g);
                } catch(RuntimeException e) {
                    outcome=-1;
                    Log.w("IdentityCollector","Identity batch failed; retry pending; size="+batch.size()
                            + " error="+e.getClass().getSimpleName());
                }
                long duration=android.os.SystemClock.elapsedRealtimeNanos()-start;
                String report=noteBatch(batch.size(),outcome,duration);
                if(report!=null) {
                    try {
                        long bytes=IdentityArchive.get(context).diskBytes();
                        io.mrarm.irc.util.DiagnosticLog.i(context,"IDENTITY",
                                () -> report+" diskBytes="+bytes);
                    } catch(RuntimeException ignored) {
                        // Optional diagnostics must never stop the writer.
                    }
                }
                synchronized(this) {
                    if(outcome==-1&&g==generation&&g==IdentityArchive.generation()) {
                        // Restore the exact ordering, including both sides of
                        // transitions, ahead of arrivals during the failed write.
                        for(int i=batch.size()-1;i>=0;i--)
                            queue.addFirst(new Pending(batch.get(i),g));
                        scheduler.accept(this::drain,retryDelay);
                        retryDelay=Math.min(30_000L,retryDelay*2);
                        return;
                    }
                    if(outcome==-1)invalidated+=batch.size();
                    retryDelay=1000;
                }
            }
        }
        /** Process-lifetime aggregate counters, no raw identities or message text. */
        private synchronized String noteBatch(int size,int outcome,long nanos) {
            batches++;
            if(outcome==1)written+=size;
            else if(outcome==0)invalidated+=size;
            else failed+=size;
            writeNanos+=nanos;
            maxWriteNanos=Math.max(maxWriteNanos,nanos);
            long now=android.os.SystemClock.elapsedRealtime();
            if(lastReport!=0 && now-lastReport<300_000L)return null;
            if(!io.mrarm.irc.util.DiagnosticLog.isEnabled(context))return null;
            lastReport=now;
            return "offered="+offered+" accepted="+accepted+" deduplicated="+deduplicated
                    +" dropped=0 invalidated="+invalidated+" written="+written
                    +" failed="+failed+" batches="+batches+" queued="+queue.size()
                    +" queuePeak="+queuePeak+" recent="+recent.size()
                    +" meanBatchMs="+(writeNanos/batches/1_000_000.0)
                    +" maxBatchMs="+(maxWriteNanos/1_000_000.0);
        }

        private synchronized void discardRecent(long g) {
            if(g==generation)recent.clear(); // failed observations must be eligible for retry
        }
    }
}
