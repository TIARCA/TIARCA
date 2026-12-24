package io.mrarm.irc.lua;

import org.junit.Test;
import static org.junit.Assert.*;

public class LuaEngineMetricsTest {
    @Test public void cpuUsesOneCoreAndNamesWorkers() {
        assertEquals("4.00%",LuaEngineMetrics.Cpu.pct(400,10000));
        assertEquals("150.00%",LuaEngineMetrics.Cpu.pct(15000,10000));
        assertEquals("n/d",LuaEngineMetrics.Cpu.pct(-1,10000));
        assertEquals(2,LuaEngineMetrics.Cpu.group("IRC Connection ",false));
        assertEquals(4,LuaEngineMetrics.Cpu.group("TiarcaStorage",false));
        assertEquals(6,LuaEngineMetrics.Cpu.group("app",true));
    }

    @Test public void performanceReportAccountsForKnownThreadsAndSandbox(){
        LuaEngineMetrics.Cpu before=new LuaEngineMetrics.Cpu(10000,500);
        LuaEngineMetrics.Cpu after=new LuaEngineMetrics.Cpu(20000,2000);
        before.threads.put("reader",new long[]{2,100});
        after.threads.put("reader",new long[]{2,500});
        after.threads.put("new",new long[]{4,200});
        before.threads.put("3:100:RenderThread",new long[]{9,200});
        after.threads.put("3:100:RenderThread",new long[]{9,600});
        long[] old={1,10000,100,0},child={1,20000,300,0};
        String report=after.report(before,child,old);
        assertTrue(report.contains("Totale: 17.00%"));
        assertTrue(report.contains("Principale: 15.00%"));
        assertTrue(report.contains("IRC + parser/eventi: 4.00%"));
        assertTrue(report.contains("Lua sandbox: 2.00%"));
        assertTrue(report.contains("Residuo: 7.00%"));
        assertTrue(report.contains("RenderThread: 4.00%"));
        assertTrue(report.contains("Thread (per nome):"));
        assertEquals(10,LuaEngineMetrics.Cpu.group("HeapTaskDaemon",false));
        assertEquals(11,LuaEngineMetrics.Cpu.group("Jit thread pool",false));
        assertEquals(12,LuaEngineMetrics.Cpu.group("pool-1-thread",false));
        child[0]=2;
        assertTrue(after.report(before,child,old).contains("Totale: n/d"));
        child[0]=1;child[1]=22000;
        assertTrue(after.report(before,child,old).contains("Lua sandbox: n/d"));
        after.available=false;
        assertTrue(after.report(before,child,old).contains("Worker identita: n/d"));
    }

    @Test public void outageCountersExcludePausedIngressAndKeepSlotsSeparate() {
        LuaEngineMetrics m = new LuaEngineMetrics();
        m.unavailable(true);
        m.beginOutage(100);
        m.unavailable(false);
        m.unavailable(true);
        m.add(LuaEngineMetrics.Count.OUTAGE_SLOTS, 3);
        m.beginOutage(200);
        LuaEngineMetrics.Gap gap = m.endOutage(1100, true);
        assertEquals(1000, gap.durationMs);
        assertEquals(1, gap.ingress);
        assertEquals(3, gap.slots);
        assertEquals(1, m.count(LuaEngineMetrics.Count.RECOVERED));
        assertNull(m.endOutage(1200, true));
        m.beginOutage(2000);
        assertTrue(m.outageLine(2300).contains("totale 1300 ms; attuale 300 ms"));
        assertNull(m.endOutage(2400, false));
        assertEquals(1, m.count(LuaEngineMetrics.Count.RECOVERED));
    }

    @Test public void separateIngressDeliveryStorageAndMemory() {
        LuaEngineMetrics m = new LuaEngineMetrics();
        m.inc(LuaEngineMetrics.Count.RECEIVED);
        m.inc(LuaEngineMetrics.Count.RECEIVED);
        m.inc(LuaEngineMetrics.Count.FILTERED);
        m.inc(LuaEngineMetrics.Count.ENQUEUED);
        m.add(LuaEngineMetrics.Count.ROSTER_ROWS, 128);
        m.inc(LuaEngineMetrics.Count.STORAGE_NOOP);
        m.memory(100);
        m.memory(50);
        m.queue(1000000);
        m.queue(3000000);
        m.nativeCall(-1);
        String result = String.join("\n", m.lines());
        assertTrue(result.contains("ricevuti 2"));
        assertTrue(result.contains("righe inviate 128"));
        assertTrue(result.contains("scritture riuscite 0; no-op 1"));
        assertTrue(result.contains("ultimo campione 50; massimo campionato 100"));
        assertTrue(result.contains("2.00/3.00 ms (n=2)"));
        assertTrue(result.contains("JNI n/d"));
        m.memoryUnavailable();
        assertTrue(String.join("\n", m.lines()).contains("ultimo campione n/d; massimo campionato 100"));
    }
    @Test public void inboxDeleteMetricsDistinguishAttemptsAndSuccessfulBatches() {
        LuaEngineMetrics m=new LuaEngineMetrics();
        long[] before=m.snapshotCounts();
        m.inc(LuaEngineMetrics.Count.INBOX_DELETE_CALLS);
        m.add(LuaEngineMetrics.Count.INBOX_DELETE_ROWS,4);
        // The first attempt failed: no success is recorded.
        m.inc(LuaEngineMetrics.Count.INBOX_DELETE_CALLS);
        m.add(LuaEngineMetrics.Count.INBOX_DELETE_ROWS,4);
        m.inboxDeletionSucceeded(4,3);
        m.inc(LuaEngineMetrics.Count.INBOX_DELETE_CALLS);
        m.add(LuaEngineMetrics.Count.INBOX_DELETE_ROWS,2);
        m.inboxDeletionSucceeded(2,2);
        String report=String.join("\n",m.lines());
        assertTrue(report.contains("tentativi 3; righe richieste 10; chiamate riuscite 2; righe rimosse 5"));
        assertTrue(report.contains("media richieste 3.00; massimo richiesto 4"));
        String delta=LuaEngineMetrics.workloadDelta(before,m.snapshotCounts());
        assertTrue(delta.contains("chiamate riuscite 2; righe richieste riuscite 6; righe rimosse 5"));
    }

}
