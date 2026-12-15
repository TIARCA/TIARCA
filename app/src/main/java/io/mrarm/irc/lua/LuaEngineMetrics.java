package io.mrarm.irc.lua;
import static io.mrarm.irc.lua.LuaEngineMetrics.Count.*;

import java.util.Locale;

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
        AUTO_TRANSPORT_REQUESTED, AUTO_TRANSPORT_WRITTEN, AUTO_TRANSPORT_FAILED, SCOPE_FILTERED, NO_ACTION, INBOX_BATCH, JOURNAL_PLANNED, JOURNAL_SYNC
    }

    private final long[] counts = new long[Count.values().length];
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
        outageIngressStart = count(Count.OUTAGE_INGRESS);
        outageSlotsStart = count(Count.OUTAGE_SLOTS);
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
        return new Gap(duration, count(Count.OUTAGE_INGRESS) - outageIngressStart,
                count(Count.OUTAGE_SLOTS) - outageSlotsStart);
    }

    synchronized String outageLine(long now) {
        long current = outageSince < 0 ? 0 : Math.max(0, now - outageSince);
        return "Interruzioni: totale " + (outageTotal + current) + " ms; attuale " + current
                + " ms; ingressi non disponibili " + c(OUTAGE_INGRESS)
                + "; slot annullati per arresto " + c(OUTAGE_SLOTS);
    }

    static final class Cpu {
        long start=-1,at,cpu,window;
        double recent=Double.NaN,peak;
        String sample(String label,long origin,long now,long used,int cores) {
            if(used<0||now<=origin||cores<=0)return label+": n/d";
            if(start!=origin||used<cpu){start=origin;at=origin;cpu=0;peak=0;}
            window=now-at;
            if(window<=0)return label+": n/d";
            recent=(used-cpu)*100d/window/cores;
            peak=Math.max(peak,recent);
            at=now;cpu=used;
            return String.format(Locale.ROOT,"%s: %.2f%% (%.1fs); media %.2f%%; picco %.2f%%",
                    label,recent,window/1000d,used*100d/(now-origin)/cores,peak);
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

    synchronized void inc(Count c) { counts[c.ordinal()]++; }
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
    private String c(Count k) { return Long.toString(counts[k.ordinal()]); }

    synchronized String[] lines() {
        return new String[]{
            "Motore Lua globale (tutte le reti), da " + Math.max(0, (System.nanoTime()-since)/1000000000L) + " s",
            "Eventi ingresso: ricevuti " + c(RECEIVED) + "; accodati " + c(ENQUEUED)
                    + "; senza destinatari " + c(FILTERED) + "; sospesi/assenti " + c(UNAVAILABLE),
            "Ingressi persi: coda piena " + c(INPUT_FULL) + "; post fallito " + c(POST_FAILED)
                    + "; invalidati " + c(STALE_INPUT),
            "Consegne script: preparate " + c(PREPARED) + "; saturazioni slot " + c(SLOT_FULL)
                    + "; rifiuti " + c(DISPATCH_REJECTED) + "; slot annullati " + c(CANCELLED_SLOTS),
            "IPC: inviati " + c(IPC_SENT) + "; errori invio " + c(IPC_FAILED)
                    + "; risposte " + c(REPLIED),
            "Consegne completate " + c(COMPLETED) + "; callback fallite " + c(CALLBACK_FAILED)
                    + "; effetti scartati " + c(EFFECTS_SKIPPED)
                    + "; destinatari AutoMod non piu verificabili " + c(STALE_MODERATION_TARGET),
            "Sandbox: arresti osservati " + c(SANDBOX_EXIT)
                    + "; LOW_MEMORY " + c(EXIT_LOW_MEMORY) + "; sistema " + c(EXIT_SYSTEM)
                    + "; crash/ANR " + c(EXIT_CRASH) + "; incerti " + c(EXIT_UNKNOWN),
            "Sandbox: tentativi bind " + c(BIND_ATTEMPT) + "; falliti "
                    + c(BIND_FAILURE) + "; connessioni ripristinate " + c(RECOVERED),
            "Latenza media/max: coda " + queue.display() + "; IPC " + ipc.display(),
            "Latenza media/max: JNI " + nativeCall.display() + "; totale " + total.display(),
            "Roster: righe inviate " + c(ROSTER_ROWS)
                    + "; query identita " + c(IDENTITY_QUERY),
            "Storage: snapshot IPC " + c(STORAGE_SNAPSHOT) + "; transazioni " + c(STORAGE_TRANSACTION)
                    + "; scritture riuscite " + c(STORAGE_WRITE) + "; no-op " + c(STORAGE_NOOP)
                    + "; errori " + c(STORAGE_FAILURE),
            "Filtro prima di Lua: "+c(SCOPE_FILTERED)+"; callback vuote senza ricevuta: "+c(NO_ACTION),
            "Storage media/max: " + storage.display(),
            "Journal: scritture " + c(JOURNAL_WRITE) + "; errori " + c(JOURNAL_FAILURE),
            "Batch: commit ingressi "+c(INBOX_BATCH)+"; callback journal accodate "+c(JOURNAL_PLANNED)+"; sync batch "+c(JOURNAL_SYNC),
            "Allocazioni Lua (byte): ultimo campione " + (memory < 0 ? "n/d" : memory)
                    + "; massimo campionato " + (peak < 0 ? "n/d" : peak)
        };
    }
}
