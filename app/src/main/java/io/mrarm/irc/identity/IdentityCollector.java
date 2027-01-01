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
    private static final long REFRESH_MS=60_000L, COALESCE_MS=2000L;
    private static Writer sharedWriter;
    private static final java.util.concurrent.ScheduledExecutorService executor =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "IdentityArchive");
                thread.setDaemon(true);
                return thread;
            });
    private final Context context;
    private final java.util.function.Supplier<String> network;
    private final Writer writer;
    private final IrcIdentityCache liveCache;
    private long nextScopePrune;
    private final String transport = java.util.UUID.randomUUID().toString();
    private long serial, scopeGeneration=-1;
    private static final class Session {
        final String scope;
        String ident,host;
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
        this(context,()->network,writer,liveCache);
    }
    IdentityCollector(Context context,java.util.function.Supplier<String> network,Writer writer,IrcIdentityCache liveCache) {
        this.context=context;this.network=network;this.writer=writer;this.liveCache=liveCache;
    }

    // Keep sessions while their live roster/cache evidence exists, not until
    // an unrelated count is reached. The observer is recreated per transport.
    synchronized void pruneScopes() {
        if(liveCache!=null)scopes.values().removeIf(s->!liveCache.hasLiveObservation(s.nick));
    }
    private static synchronized Writer shared(Context context) {
        Context app=context.getApplicationContext();
        if(sharedWriter==null||sharedWriter.context!=app)sharedWriter=new Writer(app);
        return sharedWriter;
    }
    public static PassiveIdentityObserver forNetwork(Context context,java.util.function.Supplier<String> network,
                                                      IrcIdentityCache cache) {
        Context app=context.getApplicationContext();
        return new IdentityCollector(app,network,shared(app),cache);
    }
    @Override public boolean enabled() {
        return network.get()!=null && !network.get().isEmpty() && IdentityArchiveSettings.isEnabled(context);
    }

    private String nickKey(IRCCaseMapping mapping,String nick) {
        return mapping.name()+":"+(nick==null?"":IdentityRecognition.fold(nick,mapping));
    }
    private Session fresh(IRCCaseMapping mapping,String nick,String ident,String host) {
        return new Session(transport+":"+(++serial),mapping,nick,ident,host);
    }
    private boolean conflict(Session s,String account) {
        return IdentityRecognition.authenticated(account)&&!s.authenticated.isEmpty()
                &&!s.authenticated.equals(IdentityRecognition.fold(account,s.mapping));
    }
    private void noteAccount(Session s,String account) {
        if(IdentityRecognition.authenticated(account))s.authenticated=IdentityRecognition.fold(account,s.mapping);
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
        observe(mapping,nick,ident,host,account,newNick,newIdent,newHost,newAccount,
                transition,receivedAt,null);
    }

    @Override public synchronized void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                                  String newNick,String newIdent,String newHost,String newAccount,
                                  String transition,long receivedAt,String realname) {
        long g=IdentityArchive.generation();
        if(!enabled())return;
        if(scopeGeneration!=g) {scopes.clear();scopeGeneration=g;nextScopePrune=0;}
        long clock=android.os.SystemClock.elapsedRealtime();
        if(clock>=nextScopePrune) {pruneScopes();nextScopePrune=clock+REFRESH_MS;}
        String resolvedNetwork=network.get();
        if(resolvedNetwork==null||resolvedNetwork.isEmpty())return;
        IdentityRecognition.Sample raw=new IdentityRecognition.Sample(resolvedNetwork,mapping,nick,ident,host,account,receivedAt);
        if(realname!=null)raw=raw.withRealname(realname);
        mapping=raw.mapping;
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
        IdentityRecognition.Sample before=raw.withScope(session.scope);
        IdentityRecognition.Event event;
        if(newNick!=null&&transition!=null) {
            IdentityRecognition.Sample next=new IdentityRecognition.Sample(resolvedNetwork,mapping,newNick,newIdent,newHost,newAccount,receivedAt);
            if(!next.valid()) {
                // Preserve the valid source observation without asserting a transition.
                writer.offer(new IdentityRecognition.Event(before),g);
                if(next.accountObservation())writer.offer(new IdentityRecognition.Event(next),g);
                scopes.remove(key);
                return;
            }
            // The protocol transition itself is the evidence of continuity. Reusing the
            // existing session token allows the archive transaction to join both sides;
            // account/host changes alone outside this event never receive that privilege.
            Session afterSession=session;
            noteAccount(afterSession,next.account);
            afterSession.ident=next.ident;afterSession.host=next.host;
            afterSession.nick=next.nick;
            scopes.remove(key);
            scopes.put(nickKey(mapping,newNick),afterSession);
            IdentityRecognition.Sample after=next.withScope(afterSession.scope);
            event=new IdentityRecognition.Event(before,after,IdentityRecognition.Kind.valueOf(transition));
        } else {
            event=new IdentityRecognition.Event(before);
            if("QUIT".equals(transition)||"PART".equals(transition))scopes.remove(key);
        }
        writer.offer(event,g);
    }

    /** Snapshot of process-lifetime passive archive work, without opening SQLite. */
    public static synchronized long[] performanceCounters(Context context) {
        return sharedWriter!=null&&sharedWriter.context==context.getApplicationContext()
                ?sharedWriter.counters():new long[7];
    }
    public static String performanceDelta(long[] before,long[] after) {
        return "Identity: ricevute "+(after[0]-before[0])+"; deduplicate "+(after[1]-before[1])
                +"; scritte "+(after[2]-before[2])+"; batch "+(after[3]-before[3])
                +"; ms batch "+((after[4]-before[4])/1_000_000L)
                +"; errori "+(after[5]-before[5])+"; coda "+after[6];
    }

    static final class Writer {
        private final Context context;
        private final ArrayDeque<IdentityRecognition.Event> queue=new ArrayDeque<>();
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
            String key=event.before.writerKey();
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
            if(event.after!=null)recent.put(event.after.writerKey(),event.after.at);
            queue.addLast(event);
            accepted++;
            queuePeak=Math.max(queuePeak,queue.size());
            if(!running) {
                running=true;
                scheduler.accept(this::drain,COALESCE_MS);
            }
        }

        private void drain() {
            while(true) {
                List<IdentityRecognition.Event> batch=new ArrayList<>(BATCH);
                long g;
                synchronized(this) {
                    if(queue.isEmpty()) {running=false;return;}
                    // offer() clears the queue when its generation changes.
                    g=generation;
                    while(batch.size()<BATCH&&!queue.isEmpty())batch.add(queue.removeFirst());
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
                            queue.addFirst(batch.get(i));
                        scheduler.accept(this::drain,retryDelay);
                        retryDelay=Math.min(30_000L,retryDelay*2);
                        return;
                    }
                    if(outcome==-1)invalidated+=batch.size();
                    retryDelay=1000;
                    // Full backlogs drain immediately; small arrivals during a commit
                    // join the next window rather than opening a transaction each.
                    if(outcome==1&&g==generation&&batch.size()<BATCH&&!queue.isEmpty()&&queue.size()<BATCH) {
                        scheduler.accept(this::drain,COALESCE_MS);return;
                    }
                }
            }
        }
        synchronized long[] counters(){return new long[]{offered,deduplicated,written,batches,writeNanos,failed,queue.size()};}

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
