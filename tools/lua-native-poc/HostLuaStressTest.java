package io.mrarm.irc.lua;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicInteger;

/** Host JNI only: real paced arrivals and bounded synthetic queue, not Android Binder/IRC. */
public final class HostLuaStressTest {
    private static final String ID = "16a6f13c-2b6d-4e0e-a16b-6f37e40be6d0";
    private static final String SERVER = "2598f719-dfb6-4bad-a69c-ff78cecb9315";
    private static final int MEMBERS = 1000, ACTIVE = 500, CAPACITY = 32;
    private static final byte[][] EMPTY = new byte[0][];
    private static final int[] COUNTS = new int[0];
    private static final long T = 1794400000L;
    private static long observations;
    private static final Map<String,String> persistent = new LinkedHashMap<>();
    private static byte[][] snapshot;
    private static long committedRevision;
    private static boolean statsStore(String kind, String key) {
        return "store".equals(kind) && key.matches("v4\\.stat[0-2]");
    }
    private static void refreshSnapshot() {
        snapshot=new byte[persistent.size()*2][];
        int n=0;
        for (Map.Entry<String,String> e:persistent.entrySet()) {
            snapshot[n++]=b(e.getKey()); snapshot[n++]=b(e.getValue());
        }
        committedRevision++;
    }
    private static native long fullGc();
    private static native long allocationPeak(boolean reset);
    private static final long VM_LIMIT = 2L * 1024 * 1024;
    private static byte[] b(String s) { return NativeLuaRuntime.utf8(s); }
    private static String s(byte[] b) { return NativeLuaRuntime.decode(b); }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static final class Member {
        final byte[] nick;
        final byte[][] sender;
        Member(int i) { this(i, false); }
        Member(int i, boolean changed) {
            nick = b((changed ? "Alias" : "User") + i);
            sender = new byte[][]{b("ident" + i),
                    b("simosnap-" + (changed ? "new-" : "") + i + ".vodafone.it"),
                    b(i % 5 == 0 ? "+" : ""), b((changed ? "new-account" : "account") + i),
                    b(""),b("native|1|0|01234567-89ab-cdef-0123-456789abcdef|"+(i+1)+"|0|"+(i+1))};
        }
    }
    private static final class Arrival {
        final Member member;
        final long due;
        Arrival(Member member, long due) { this.member = member; this.due = due; }
    }
    private static byte[][] run(String kind, byte[] nick, String text, long time,
                               byte[][] sender, byte[][] storage, long revision) {
        byte[][] result = HostAutoModSamples.dispatchWithMetadata(ID, kind, b(SERVER),
                b("#room"), nick, b(text), b("normal"), time, EMPTY, COUNTS,
                false, EMPTY, false, true, snapshot==null?storage:snapshot, true, sender,
                snapshot==null?revision:committedRevision,
                b("message".equals(kind) ? SERVER + ":" + (++observations) : ""), EMPTY, null);
        // Presence does not enter the Lua VM: the central engine owns recognition.
        if ("join".equals(kind)||"nick".equals(kind)) {
            check(result==null,"Native-only AutoMod must not subscribe to "+kind);
            return EMPTY;
        }
        check(result != null && result.length >= 1 && "OK".equals(s(result[0])),
                "Runtime failed: " + kind + " " + s(nick) + " " + (result == null ? "null" : s(result[0])));
        if(snapshot!=null) {
            int writes=0;
            for(int i=1;i<result.length;i+=3) {
                String kindName=s(result[i]),key=s(result[i+1]);
                if(statsStore(kindName,key)) {
                    check(++writes==1 && result[i+2].length<=4096, "Bounded stats write");
                    persistent.put(key,s(result[i+2]));
                } else check(!"store".equals(kindName) && !"erase".equals(kindName) && !"query".equals(kindName),
                        "Unexpected moderation archive write/query in synthetic live workload");
            }
            if(writes>0) refreshSnapshot();
        }
        return result;
    }
    private static void checkStats(long at, int warnings,int sanctions) {
        byte[][] result=run("command",b("me"),"mod stats all",at,EMPTY,snapshot,committedRevision);
        boolean found=false;
        for(int i=1;i<result.length;i+=3)
            if("show".equals(s(result[i]))) {
                String output=s(result[i+2]);
                found=output.contains("Avvisi: "+warnings) && output.contains("Totale sanzioni richieste: "+sanctions) && !output.contains("In attesa:");
                check(found,"Wrong persisted live statistics: "+output);
            }
        check(found,"Missing stats result");
    }
    private static byte[][] configure() {
        snapshot=null; persistent.clear(); HostAutoModSamples.clear(); committedRevision=1;
        byte[][] reply = run("command", b("me"), "mod canali add #room", T, EMPTY, EMPTY, 1);
        Map<String, String> state = new LinkedHashMap<>();
        for (int i=1;i<reply.length;i+=3)
            if ("store".equals(s(reply[i]))) state.put(s(reply[i+1]), s(reply[i+2]));
        check(HostAutoModSamples.configuredChannel(ID,SERVER,"#room"), "V4 did not persist channel configuration");
        run("command",b("me"),"mod motore b2 live",T,EMPTY,EMPTY,1);
        run("command",b("me"),"mod motore c live",T,EMPTY,EMPTY,1);
        byte[][] pairs = new byte[state.size()*2][];
        int n=0;
        for (Map.Entry<String,String> e:state.entrySet()) {
            pairs[n++]=b(e.getKey()); pairs[n++]=b(e.getValue());
        }
        persistent.putAll(state); refreshSnapshot();
        return pairs;
    }
    private static double percentile(long[] values, int n, double p) {
        if (n == 0) return Double.NaN;
        Arrays.sort(values,0,n);
        return values[Math.max(0,(int)Math.ceil(p*n)-1)]/1e6;
    }
    private static void scenario(byte[] source, Member[] members, int rate) throws Exception {
        NativeLuaRuntime.clear();
        allocationPeak(true);
        check("OK".equals(s(NativeLuaRuntime.load(ID, source))), "V4 failed to load");
        int requiredEvents = (1 << 0) | (1 << 3) | (1 << 8) | (1 << 13);
        int mask = NativeLuaRuntime.eventMask(ID);
        check(mask >= 0 && (mask & requiredEvents) == requiredEvents,
                "V4 must register message, command, timer and identity callbacks");
        byte[][] stored = configure();
        // Seed two B2 announcements; the third follows its five-minute span.
        for (int round=0;round<2;round++)
            for (int i=0;i<ACTIVE;i++)
                check(detections(run("message",members[MEMBERS-ACTIVE+i].nick,"cerco ragazza",
                        T+1+round*300,members[MEMBERS-ACTIVE+i].sender,stored,2),"B2")==0,
                        "Ordinary announcement triggered before third occurrence");
        ArrayBlockingQueue<Arrival> queue = new ArrayBlockingQueue<>(CAPACITY);
        AtomicInteger dropped = new AtomicInteger(), high = new AtomicInteger();
        long period = 1_000_000_000L/rate;
        long start = System.nanoTime()+100_000_000L;
        Thread producer = new Thread(() -> {
            for (int i=0;i<ACTIVE;i++) {
                long due=start+i*period;
                long remaining;
                while ((remaining=due-System.nanoTime())>0) LockSupport.parkNanos(remaining);
                if (!queue.offer(new Arrival(members[MEMBERS-ACTIVE+i],due))) dropped.incrementAndGet();
                else high.accumulateAndGet(queue.size(),Math::max);
            }
        },"lua-stress-arrivals");
        producer.setDaemon(true);
        producer.start();
        long[] latency=new long[ACTIVE], execution=new long[ACTIVE];
        int processed=0, detected=0;
        long maxBytes=NativeLuaRuntime.allocatedBytes();
        while (producer.isAlive() || !queue.isEmpty()) {
            Arrival arrival=queue.poll(100,TimeUnit.MILLISECONDS);
            if (arrival==null) continue;
            long before=System.nanoTime();
            byte[][] result=run("message",arrival.member.nick,"cerco ragazza",
                    T+601+(arrival.due-start)/1_000_000_000L,arrival.member.sender,stored,2);
            long end=System.nanoTime();
            latency[processed]=end-arrival.due;
            execution[processed]=end-before;
            processed++;
            boolean found=false;
            for(int i=1;i<result.length;i+=3) {
                String kind=s(result[i]);
                check(!"query".equals(kind) && !"erase".equals(kind) &&
                        (!"store".equals(kind) || statsStore(kind,s(result[i+1]))),
                        "Unexpected query/moderation write during synthetic live message");
                if("log".equals(kind) && s(result[i+2]).startsWith("AutoModV4 ")) found=true;
            }
            if(found) detected++;
            maxBytes=Math.max(maxBytes,NativeLuaRuntime.allocatedBytes());
        }
        producer.join();
        double seconds=(System.nanoTime()-start)/1e9;
        check(processed+dropped.get()==ACTIVE,"Arrival accounting mismatch");
        check(detected==processed,"V4 missed a seeded announcement");
        checkStats(T+1000,detected,0);
        System.out.printf(Locale.ROOT,
            "host rate=%d/s members=%d active=%d offered=%d processed=%d dropped=%d detections=%d duration=%.2fs throughput=%.2f/s queue_sample_max=%d latency_p95=%.3fms latency_p99=%.3fms JNI_p95=%.3fms lua_peak_sample=%dB%n",
            rate,MEMBERS,ACTIVE,ACTIVE,processed,dropped.get(),detected,seconds,processed/seconds,
            high.get(),percentile(latency,processed,.95),percentile(latency,processed,.99),
            percentile(execution,processed,.95),maxBytes);
        check(processed>0,"No events processed");
        System.out.printf(Locale.ROOT,
                "host rate=%d/s allocator_peak=%dB after_full_gc=%dB%n",
                rate, allocationPeak(false), fullGc());
        NativeLuaRuntime.clear();
        check(NativeLuaRuntime.allocatedBytes()==0,"Lua allocations remain after clear");
    }
    private static int detections(byte[][] response, String engine) {
        int count=0;
        for (int i=1; i<response.length; i+=3) {
            String kind=s(response[i]), value=s(response[i+2]);
            check(!"query".equals(kind) && !"erase".equals(kind) &&
                    (!"store".equals(kind) || statsStore(kind,s(response[i+1]))),
                    "Unexpected query/moderation write in mixed synthetic live workload");
            if ("log".equals(kind) && value.startsWith("AutoModV4 ") &&
                    value.contains("motore "+engine)) count++;
        }
        return count;
    }
    private static void measure(String phase) {
        long before=NativeLuaRuntime.allocatedBytes();
        long peak=allocationPeak(false);
        long retained=fullGc();
        System.out.printf(Locale.ROOT,
                "memory phase=%s before_gc=%dB retained=%dB true_peak=%dB retained_pct=%.2f%% target=75%% %n",
                phase,before,retained,peak,100.0*retained/VM_LIMIT);
        check(retained<VM_LIMIT,"Live heap exhausted in "+phase);
        allocationPeak(true);
    }
    /** Actual B2/C callbacks under churn and alias changes. */
    private static void mixed(byte[] source, Member[] members) {
        NativeLuaRuntime.clear();allocationPeak(true);
        check("OK".equals(s(NativeLuaRuntime.load(ID,source))),"Mixed V4 load");
        byte[][] stored=configure();
        measure("configured");
        int first=MEMBERS-ACTIVE;
        for(int i=0;i<MEMBERS;i++)
            run("join",members[i].nick,"",T+1+i/100,members[i].sender,stored,2);
        measure("1000-joins");
        for(int i=first;i<MEMBERS;i++)
            check(detections(run("message",members[i].nick,"il sole illumina questa strada numero "+i,
                    T+20,members[i].sender,stored,2),"C")==0,"First C occurrence");
        for(int i=MEMBERS;i<MEMBERS+1000;i++) {
            Member quiet=new Member(i);
            run("join",quiet.nick,"",T+30+i/100,quiet.sender,stored,2);
        }
        Member[] aliases=new Member[ACTIVE];
        for(int i=first;i<MEMBERS;i++) {
            Member changed=new Member(i,true);aliases[i-first]=changed;
            run("nick",members[i].nick,s(changed.nick),T+55,members[i].sender,stored,2);
        }
        measure("500-nick-changes");
        int c=0;
        for(int round=1;round<=3;round++)
            for(int i=first;i<MEMBERS;i++) {
                Member m=aliases[i-first];
                c+=detections(run("message",m.nick,"il sole illumina questa strada numero "+i,
                        T+20+round*300,m.sender,stored,2),"C");
            }
        check(c==ACTIVE,"C exact history survives aliases: "+c);
        measure("500-aliased-users-C-detections");
        int ads=0;
        for(int round=0;round<3;round++)
            for(Member m:aliases)
                ads+=detections(run("message",m.nick,"Donna in privato?",
                        T+24000+round*300,m.sender,stored,2),"B2");
        check(ads==ACTIVE,"B2 equivalent announcements: "+ads);
        checkStats(T+25000,c,ads);
        measure("B2-and-C-together");
        run("timer",b(""),"",T+90000,EMPTY,stored,2);
        measure("after-identity-ttl");
        System.out.printf(Locale.ROOT,"mixed verified C=%d B2=%d, no runtime errors%n",c,ads);
        NativeLuaRuntime.clear();
        check(NativeLuaRuntime.allocatedBytes()==0,"Mixed VM leaked allocator bytes");
    }

    public static void main(String[] args) throws Exception {
        byte[] source=Files.readAllBytes(Path.of("docs/lua-examples/automod_v4.lua"));
        Member[] members=new Member[MEMBERS];
        for(int i=0;i<MEMBERS;i++) members[i]=new Member(i);
        mixed(source,members);
        for(int rate:new int[]{5,10,25,50}) scenario(source,members,rate);
    }
}
