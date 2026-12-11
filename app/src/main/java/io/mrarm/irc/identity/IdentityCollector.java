package io.mrarm.irc.identity;

import android.content.Context;
import android.util.Log;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.PassiveIdentityObserver;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One bounded, serial writer across networks and connections. No database access
 * from IRC callbacks, no message text and no automatic WHO requests.
 */
public final class IdentityCollector implements PassiveIdentityObserver {
    private static final int QUEUE_LIMIT=4096, RECENT_LIMIT=4096, BATCH=128;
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
    private final String transport = java.util.UUID.randomUUID().toString();
    private long serial, scopeGeneration=-1;
    private final LinkedHashMap<String,String> scopes=new LinkedHashMap<String,String>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,String> eldest) {
            return size()>RECENT_LIMIT;
        }
    };
    private IdentityCollector(Context context,String network,Writer writer) {
        this.context=context;this.network=network;this.writer=writer;
    }
    private static synchronized Writer shared(Context context) {
        Context app=context.getApplicationContext();
        if(instance==null||instance.context!=app)
            instance=new IdentityCollector(app,"",new Writer(app));
        return instance.writer;
    }
    public static PassiveIdentityObserver forEndpoint(Context context,String host,int port) {
        Context app=context.getApplicationContext();
        return new IdentityCollector(app,IdentityRecognition.network(host,port),shared(app));
    }
    @Override public boolean enabled() {
        return !network.isEmpty() && IdentityArchiveSettings.isEnabled(context);
    }

    private String nickKey(String nick) {
        return nick==null?"":nick.toLowerCase(java.util.Locale.ROOT);
    }
    private String scope(String nick) {
        return scopes.computeIfAbsent(nickKey(nick),key->transport+":"+(++serial));
    }

    @Override public synchronized void observe(IRCCaseMapping mapping,String nick,String ident,String host,String account,
                                  String newNick,String newIdent,String newHost,String newAccount,
                                  String transition,long receivedAt) {
        long g=IdentityArchive.generation();
        if(!enabled())return;
        if(scopeGeneration!=g) {scopes.clear();scopeGeneration=g;}
        // An exact raw tuple is not a ninth criterion. Unkeyed records use
        // a transport/observed-nick lifetime, not a 30-day shared tuple.
        if("JOIN".equals(transition)) scopes.remove(nickKey(nick));
        IdentityRecognition.Sample before=new IdentityRecognition.Sample(network,mapping,nick,ident,host,account,receivedAt,scope(nick));
        if(!before.valid())return;
        IdentityRecognition.Event event;
        if(newNick!=null && transition!=null) {
            if("NICK_CHANGE".equals(transition)) {
                scopes.remove(nickKey(nick));
                scopes.remove(nickKey(newNick));
            }
            IdentityRecognition.Sample after=new IdentityRecognition.Sample(network,mapping,newNick,newIdent,newHost,newAccount,receivedAt,scope(newNick));
            if(!after.valid())return;
            event=new IdentityRecognition.Event(before,after,IdentityRecognition.Kind.valueOf(transition));
        } else {
            event=new IdentityRecognition.Event(before);
            if("QUIT".equals(transition)||"PART".equals(transition)) scopes.remove(nickKey(nick));
        }
        writer.offer(event,g);
    }
    private static final class Pending {
        final IdentityRecognition.Event event;
        final long generation;
        Pending(IdentityRecognition.Event event,long generation) {this.event=event;this.generation=generation;}
    }
    private static final class Writer {
        private final Context context;
        private final ArrayDeque<Pending> queue=new ArrayDeque<>();
        private final LinkedHashMap<String,Long> recent=new LinkedHashMap<String,Long>(64,.75f,true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String,Long> eldest) {
                return size()>RECENT_LIMIT;
            }
        };
        private long generation=-1,dropped;
        private boolean running;
        Writer(Context context){this.context=context;}

        synchronized void offer(IdentityRecognition.Event event,long g) {
            if(g!=IdentityArchive.generation())return;
            if(generation!=g) {queue.clear();recent.clear();generation=g;}
            String key=event.before.tuple();
            if(event.after==null) {
                Long last=recent.get(key);
                if(last!=null&&event.before.at>=last&&event.before.at-last<REFRESH_MS)return;
            }
            if(queue.size()>=QUEUE_LIMIT) {
                if(++dropped==1||dropped%1000==0)
                    Log.w("IdentityCollector","Identity queue full; dropped="+dropped);
                return;
            }
            recent.put(key,event.before.at);
            if(event.after!=null)recent.put(event.after.tuple(),event.after.at);
            queue.addLast(new Pending(event,g));
            if(!running) {
                running=true;
                executor.schedule(this::drain,200,java.util.concurrent.TimeUnit.MILLISECONDS);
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
                try {
                    boolean written=IdentityArchive.get(context).recordRecognitionBatch(batch,g);
                    if(!written) discardRecent(g);
                } catch(RuntimeException e) {
                    discardRecent(g);
                    Log.w("IdentityCollector","Identity batch failed; size="+batch.size()
                            + " error="+e.getClass().getSimpleName());
                }
            }
        }
        private synchronized void discardRecent(long g) {
            if(g==generation)recent.clear(); // failed observations must be eligible for retry
        }
    }
}
