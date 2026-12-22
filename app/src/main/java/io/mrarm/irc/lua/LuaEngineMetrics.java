package io.mrarm.irc.lua;
import static io.mrarm.irc.lua.LuaEngineMetrics.Count.*;

import java.util.*;
import java.io.*;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

/** Process-wide, bounded, in-memory diagnostic counters. No IRC text or identities. */
final class LuaEngineMetrics {
    enum Count {
        RECEIVED, FILTERED, UNAVAILABLE, ENQUEUED, INPUT_FULL, POST_FAILED,
        STALE_INPUT, PREPARED, SLOT_FULL, DISPATCH_REJECTED, CANCELLED_SLOTS,
        IPC_SENT, IPC_FAILED, REPLIED, CALLBACK_FAILED, COMPLETED, EFFECTS_SKIPPED, STALE_MODERATION_TARGET,
        ROSTER_ROWS, IDENTITY_QUERY, STORAGE_SNAPSHOT,
        STORAGE_TRANSACTION, STORAGE_WRITE, STORAGE_NOOP, STORAGE_FAILURE, JOURNAL_WRITE, JOURNAL_FAILURE,
        SANDBOX_EXIT, EXIT_LOW_MEMORY, EXIT_SYSTEM, EXIT_CRASH, EXIT_UNKNOWN,
        BIND_ATTEMPT, BIND_FAILURE, RECOVERED, OUTAGE_INGRESS, OUTAGE_SLOTS,
        INBOX_WRITTEN, INBOX_COMMITTED, INBOX_REPLAYED, INBOX_DISCARDED, INBOX_ABANDONED, INBOX_FAILURE,
        AUTO_EFFECT_QUEUED, AUTO_EFFECT_HANDLED, AUTO_EFFECT_INVALIDATED, AUTO_EFFECT_REJECTED, AUTO_EFFECT_WAIT,
        AUTO_TRANSPORT_REQUESTED, AUTO_TRANSPORT_WRITTEN, AUTO_TRANSPORT_FAILED, SCOPE_FILTERED, NO_ACTION, INBOX_BATCH, JOURNAL_PLANNED, JOURNAL_SYNC, INBOX_HEAD_BATCH, IPC_REQUEST_TRANSACTIONS, IPC_REQUEST_BATCHES,
        CPU_INGRESS_NS, CPU_PREPARE_NS, CPU_SEND_NS, CPU_REPLY_NS, STORAGE_DELTA,
        INBOX_DELETE_CALLS, INBOX_DELETE_ROWS, INBOX_DELETE_SUCCEEDED, INBOX_DELETE_SUCCESS_REQUESTED, INBOX_DELETE_REMOVED
    }

    private final long[] counts = new long[Count.values().length];
    private long largestInboxDelete;
    synchronized void inboxDeletionSucceeded(int requested,int removed) {
        counts[INBOX_DELETE_SUCCEEDED.ordinal()]++;
        counts[INBOX_DELETE_SUCCESS_REQUESTED.ordinal()]+=requested;
        counts[INBOX_DELETE_REMOVED.ordinal()]+=removed;
        largestInboxDelete=Math.max(largestInboxDelete,requested);
    }
    private final java.util.concurrent.atomic.AtomicLong phaseDeadline=new java.util.concurrent.atomic.AtomicLong();
    private final ThreadLocal<Boolean> measuringPhase=new ThreadLocal<>();
    void startPhaseWindow(){phaseDeadline.set(SystemClock.elapsedRealtime()+70_000L);}
    long beginPhase(){
        long deadline=phaseDeadline.get();
        if(deadline==0)return -1;
        if(SystemClock.elapsedRealtime()>deadline){phaseDeadline.compareAndSet(deadline,0);return -1;}
        if(measuringPhase.get()!=null)return -1;
        long start=android.os.Debug.threadCpuTimeNanos();
        if(start>=0)measuringPhase.set(Boolean.TRUE);
        return start;
    }
    void endPhase(Count phase,long start){
        if(start<0)return;
        long elapsed=android.os.Debug.threadCpuTimeNanos()-start;
        measuringPhase.remove();
        if(elapsed>=0)add(phase,elapsed);
    }
    private final Latency queue = new Latency(), ipc = new Latency(),
            nativeCall = new Latency(), total = new Latency(), storage = new Latency();
    private final long since = System.nanoTime();
    private long memory = -1, peak = -1;
    private long outageSince = -1, outageTotal, outageIngressStart, outageSlotsStart;

    static final class Gap {
        final long durationMs, ingress, slots;
        Gap(long durationMs, long ingress, long slots) {
            this.durationMs = durationMs;
            this.ingress = ingress;
            this.slots = slots;
        }
    }

    synchronized void beginOutage(long now) {
        if (outageSince >= 0) return;
        outageSince = now;
        outageIngressStart = count(OUTAGE_INGRESS);
        outageSlotsStart = count(OUTAGE_SLOTS);
    }

    synchronized void unavailable(boolean engineAbsent) {
        inc(UNAVAILABLE);
        if (engineAbsent && outageSince >= 0) inc(OUTAGE_INGRESS);
    }

    synchronized Gap endOutage(long now, boolean recovered) {
        if (outageSince < 0) return null;
        long duration = Math.max(0, now - outageSince);
        outageTotal += duration;
        outageSince = -1;
        if (!recovered) return null;
        inc(RECOVERED);
        return new Gap(duration, count(OUTAGE_INGRESS) - outageIngressStart,
                count(OUTAGE_SLOTS) - outageSlotsStart);
    }

    synchronized String outageLine(long now) {
        long current = outageSince < 0 ? 0 : Math.max(0, now - outageSince);
        return "Interruzioni: totale " + (outageTotal + current) + " ms; attuale " + current
                + " ms; ingressi non disponibili " + c(OUTAGE_INGRESS)
                + "; slot annullati per arresto " + c(OUTAGE_SLOTS);
    }

    static final class Cpu {
        static final String[] LABELS={"Totale","Principale","IRC + parser/eventi","Worker identita","Worker cronologie","Lua host","Main/UI","Lua sandbox","Residuo","RenderThread","GC/ART","JIT","Altri thread"};
        final long at,used;
        final Map<String,long[]> threads=new HashMap<>();
        boolean available=true;

        static int group(String name,boolean main){
            if(main)return 6;
            if(name.startsWith("IRC Connection")||name.equals("TiarcaIRC"))return 2;
            if(name.startsWith("IdentityArchive")||name.equals("PrivateRoute")||name.startsWith("HistoricalAvata"))return 3;
            if(name.equals("TiarcaStorage"))return 4;
            if(name.startsWith("tiarca-lua-"))return 5;
            if(name.startsWith("RenderThread"))return 9;
            if(name.matches("HeapTaskDaemon|GC.*|ReferenceQueue.*|Finalizer.*"))return 10;
            return name.startsWith("Jit")||name.startsWith("JIT")?11:12;
        }
        Cpu(long at,long used){this.at=at;this.used=used;}
        Cpu(){
            this(SystemClock.elapsedRealtime(),Process.getElapsedCpuTime());
            try{
                long hz=Os.sysconf(OsConstants._SC_CLK_TCK);
                for(File task:new File("/proc/self/task").listFiles()){
                    try(BufferedReader in=new BufferedReader(new FileReader(new File(task,"stat")))){
                        String stat=in.readLine();
                        int end=stat.lastIndexOf(')');
                        String name=stat.substring(stat.indexOf('(')+1,end);
                        int g=group(name,task.getName().equals(""+Process.myPid()));
                        String[] v=stat.substring(end+2).split(" +");
                        threads.put(task.getName()+":"+v[19]+":"+name,new long[]{g,(Long.parseLong(v[11])+Long.parseLong(v[12]))*1000/hz});
                    }catch(FileNotFoundException gone){if(task.exists())available=false;}
                }
            }catch(IOException|RuntimeException e){available=false;}
        }
        static String pct(long cpu,long ms){
            return cpu<0||ms<=0?"n/d":String.format(Locale.ROOT,"%.2f%%",100d*cpu/ms);
        }
        String report(Cpu base,long[] child,long[] old){
            long ms=at-(base==null?Process.getStartElapsedRealtime():base.at),app=used-(base==null?0:base.used);
            long lua=child==null||Math.abs(child[1]-at)>=1000?-1:base==null?child[2]:
                    old!=null&&child[0]==old[0]&&Math.abs(old[1]-base.at)<1000?child[2]-old[2]:-1;
            long[] totals=new long[LABELS.length];
            totals[0]=lua<0?-1:app+lua;totals[1]=totals[8]=app;totals[7]=lua;
            Map<String,Long> byName=new HashMap<>();
            for(String key:threads.keySet()){
                long[] v=threads.get(key),prior=base==null?null:base.threads.get(key);
                if(base==null||prior!=null){
                    long n=Math.max(0,v[1]-(prior==null?0:prior[1]));
                    totals[(int)v[0]]+=n;totals[8]-=n;
                    if(n>0)byName.merge(key.substring(key.indexOf(':',key.indexOf(':')+1)+1),n,Long::sum);
                }
            }
            boolean ok=available&&(base==null||base.available);
            if(!ok){Arrays.fill(totals,2,7,-1);Arrays.fill(totals,8,totals.length,-1);}
            StringBuilder out=new StringBuilder(base==null?"dall'avvio (processi attuali)":(ms/1000d)+" s");
            for(int j=0;j<totals.length;j++)
                out.append('\n').append(LABELS[j]).append(": ").append(pct(totals[j],ms));
            if(ok){
                out.append("\nThread (per nome):");
                byName.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).forEach(x->
                        out.append('\n').append(x.getKey()).append(": ").append(pct(x.getValue(),ms)));
            }
            return out.toString();
        }
    }
    static final class Latency {
        long n, sum, max;
        void add(long nanos) {
            if (nanos < 0) return;
            n++;
            sum += nanos;
            max = Math.max(max, nanos);
        }
        String display() {
            return n == 0 ? "n/d" : String.format(Locale.ROOT,
                    "%.2f/%.2f ms (n=%d)", sum / (double)n / 1e6, max / 1e6, n);
        }
    }

    void inc(Count c) { add(c,1); }
    synchronized void add(Count c, long n) { counts[c.ordinal()] += n; }
    synchronized long count(Count c) { return counts[c.ordinal()]; }
    synchronized void queue(long n) { queue.add(n); }
    synchronized void ipc(long n) { ipc.add(n); }
    synchronized void nativeCall(long n) { nativeCall.add(n); }
    synchronized void total(long n) { total.add(n); }
    synchronized void storage(long n) { storage.add(n); }
    synchronized void memory(long bytes) {
        if (bytes < 0) return;
        memory = bytes;
        peak = Math.max(peak, bytes);
    }
    synchronized void memoryUnavailable() { memory = -1; }
    private long c(Count k) { return counts[k.ordinal()]; }
    synchronized String counters(String format,Count... keys){
        Object[] values=new Object[keys.length];
        for(int i=0;i<keys.length;i++)values[i]=c(keys[i]);
        return String.format(Locale.ROOT,format,values);
    }

    synchronized long[] snapshotCounts(){return counts.clone();}
    private static long delta(long[] before,long[] after,Count c){return after[c.ordinal()]-before[c.ordinal()];}
    static String workloadDelta(long[] before,long[] after){
        return "Lua: eventi "+delta(before,after,RECEIVED)+"; accodati "+delta(before,after,ENQUEUED)
                +"; righe inbox "+delta(before,after,INBOX_WRITTEN)+"; commit "+delta(before,after,INBOX_BATCH)
                +"; letture teste FIFO "+delta(before,after,INBOX_HEAD_BATCH)
                +"; chiamate cancellazione FIFO "+delta(before,after,INBOX_DELETE_CALLS)
                +"; righe richieste "+delta(before,after,INBOX_DELETE_ROWS)
                +"; chiamate riuscite "+delta(before,after,INBOX_DELETE_SUCCEEDED)
                +"; righe richieste riuscite "+delta(before,after,INBOX_DELETE_SUCCESS_REQUESTED)
                +"; righe rimosse "+delta(before,after,INBOX_DELETE_REMOVED)
                +"; IPC "+delta(before,after,IPC_SENT)+"/"+delta(before,after,REPLIED)
                +"; Binder richieste "+delta(before,after,IPC_REQUEST_TRANSACTIONS)
                +" (batch "+delta(before,after,IPC_REQUEST_BATCHES)+")"
                +"; snapshot "+delta(before,after,STORAGE_SNAPSHOT)+"; delta "+delta(before,after,STORAGE_DELTA)
                +"; scritture "+delta(before,after,STORAGE_WRITE)+"; errori inbox "+delta(before,after,INBOX_FAILURE)
                +"\nLua CPU host ms: ingresso "+delta(before,after,CPU_INGRESS_NS)/1_000_000L
                +"; preparazione "+delta(before,after,CPU_PREPARE_NS)/1_000_000L
                +"; invio "+delta(before,after,CPU_SEND_NS)/1_000_000L
                +"; risposte "+delta(before,after,CPU_REPLY_NS)/1_000_000L;
    }

    synchronized String[] lines() {
        return new String[]{
            "Motore Lua globale (tutte le reti), da " + Math.max(0, (System.nanoTime()-since)/1000000000L) + " s",
            counters("Eventi ingresso: ricevuti %d; accodati %d; senza destinatari %d; sospesi/assenti %d",RECEIVED,ENQUEUED,FILTERED,UNAVAILABLE),
            counters("Ingressi persi: coda piena %d; post fallito %d; invalidati %d",INPUT_FULL,POST_FAILED,STALE_INPUT),
            counters("Consegne script: preparate %d; saturazioni slot %d; rifiuti %d; slot annullati %d",PREPARED,SLOT_FULL,DISPATCH_REJECTED,CANCELLED_SLOTS),
            counters("IPC: inviati %d; errori invio %d; risposte %d",IPC_SENT,IPC_FAILED,REPLIED),
            counters("Binder eventi: transazioni richieste %d; batch %d",IPC_REQUEST_TRANSACTIONS,IPC_REQUEST_BATCHES),
            counters("Consegne completate %d; callback fallite %d; effetti scartati %d; destinatari AutoMod non piu verificabili %d",COMPLETED,CALLBACK_FAILED,EFFECTS_SKIPPED,STALE_MODERATION_TARGET),
            counters("Sandbox: arresti osservati %d; LOW_MEMORY %d; sistema %d; crash/ANR %d; incerti %d",SANDBOX_EXIT,EXIT_LOW_MEMORY,EXIT_SYSTEM,EXIT_CRASH,EXIT_UNKNOWN),
            counters("Sandbox: tentativi bind %d; falliti %d; connessioni ripristinate %d",BIND_ATTEMPT,BIND_FAILURE,RECOVERED),
            "Latenza media/max: coda " + queue.display() + "; IPC " + ipc.display(),
            "Latenza media/max: JNI " + nativeCall.display() + "; totale " + total.display(),
            counters("Roster: righe inviate %d; query identita %d",ROSTER_ROWS,IDENTITY_QUERY),
            counters("Storage: snapshot IPC %d; delta %d; transazioni %d; scritture riuscite %d; no-op %d; errori %d",STORAGE_SNAPSHOT,STORAGE_DELTA,STORAGE_TRANSACTION,STORAGE_WRITE,STORAGE_NOOP,STORAGE_FAILURE),
            "Filtro prima di Lua: "+c(SCOPE_FILTERED)+"; callback vuote senza ricevuta: "+c(NO_ACTION),
            "Storage media/max: " + storage.display(),
            counters("FIFO cancellazioni: tentativi %d; righe richieste %d; chiamate riuscite %d; righe rimosse %d",INBOX_DELETE_CALLS,INBOX_DELETE_ROWS,INBOX_DELETE_SUCCEEDED,INBOX_DELETE_REMOVED),
            String.format(Locale.ROOT,"FIFO gruppi riusciti: media richieste %.2f; massimo richiesto %d",
                    c(INBOX_DELETE_SUCCEEDED)==0?0.0:(double)c(INBOX_DELETE_SUCCESS_REQUESTED)/c(INBOX_DELETE_SUCCEEDED),largestInboxDelete),
            counters("Journal: scritture %d; errori %d",JOURNAL_WRITE,JOURNAL_FAILURE),
            counters("Batch: commit ingressi %d; callback journal accodate %d; sync batch %d",INBOX_BATCH,JOURNAL_PLANNED,JOURNAL_SYNC),
            "Allocazioni Lua (byte): ultimo campione " + (memory < 0 ? "n/d" : memory)
                    + "; massimo campionato " + (peak < 0 ? "n/d" : peak)
        };
    }
}
