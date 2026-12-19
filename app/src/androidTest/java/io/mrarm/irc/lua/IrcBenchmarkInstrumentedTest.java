package io.mrarm.irc.lua;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;
import io.mrarm.irc.*;
import io.mrarm.irc.chat.ChatFragment;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.identity.IdentityCollector;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.dto.*;
import io.mrarm.chatlib.message.MessageStorageApi;
import io.mrarm.chatlib.message.MessageListener;
import static org.junit.Assert.*;

/** Disposable emulator only. The completion observer is active in debug builds only. */
@RunWith(AndroidJUnit4.class)
public class IrcBenchmarkInstrumentedTest {
    private static final String NETWORK = "2598f719-dfb6-4bad-a69f-ff78cecb9315";
    private static final String AUTO = "31f369c3-a99f-4ce1-bd2c-5b5d984b24ab";
    private static final String CHANNEL = "#bench";
    private static final List<String> CHANNELS = Arrays.asList(CHANNEL, "#bench2", "#bench3");
    private static final Pattern TEXT = Pattern.compile("^fixture (?:message|notice|action) (\\d{6})(?: .*)?$");
    private interface Condition { boolean ready() throws Exception; }

    private static void await(String name, long millis, Condition condition) throws Exception {
        long end = SystemClock.elapsedRealtime() + millis;
        while (SystemClock.elapsedRealtime() < end) {
            if (condition.ready()) return;
            SystemClock.sleep(100);
        }
        fail("Timeout: " + name);
    }
    private static void write(Context app, String name, String content) throws Exception {
        Files.write(new File(app.getFilesDir(), name).toPath(), content.getBytes(StandardCharsets.UTF_8));
    }
    private static Integer index(MessageInfo m) {
        if (m.getMessage() == null) return null;
        Matcher match = TEXT.matcher(m.getMessage());
        return match.matches() ? Integer.parseInt(match.group(1)) : null;
    }
    private static JSONObject delta(long[] before, long[] after, String[] names) throws Exception {
        JSONObject out = new JSONObject();
        for (int i=0; i<before.length; i++) out.put(names == null ? String.valueOf(i) : names[i], after[i]-before[i]);
        return out;
    }
    private static long pendingProxy(long[] c) {
        return c[LuaEngineMetrics.Count.INBOX_WRITTEN.ordinal()]
                -c[LuaEngineMetrics.Count.INBOX_COMMITTED.ordinal()]
                -c[LuaEngineMetrics.Count.INBOX_DISCARDED.ordinal()]
                -c[LuaEngineMetrics.Count.INBOX_ABANDONED.ordinal()];
    }
    private static LuaEngineMetrics metrics(LuaScriptDispatcher dispatcher) throws Exception {
        // Test-only access to the existing counters, not a production diagnostic API.
        Field field = LuaScriptDispatcher.class.getDeclaredField("metrics");
        field.setAccessible(true);
        return (LuaEngineMetrics) field.get(dispatcher);
    }
    private static boolean visible(Instrumentation inst, MainActivity activity, boolean background) {
        AtomicBoolean result = new AtomicBoolean();
        inst.runOnMainSync(() -> result.set(IRCApplication.isInBackground() == background &&
                (background || (activity.hasWindowFocus() &&
                activity.getCurrentFragment() instanceof ChatFragment &&
                CHANNEL.equals(((ChatFragment) activity.getCurrentFragment()).getCurrentChannel())))));
        return result.get();
    }

    private static void importBenchmarkScript(Instrumentation inst, LuaScriptStore store,
                                              String name, String id) throws Exception {
        byte[] source;
        try (InputStream input = inst.getContext().getAssets().open("benchmark/" + name)) {
            source = LuaScriptStore.readBounded(input, LuaScriptStore.MAX_SOURCE_BYTES);
        }
        // Test-only invocation of the real import implementation, including checksum,
        // source validation and atomic metadata persistence; never bypass enable().
        Method method = LuaScriptStore.class.getDeclaredMethod("importData",
                String.class, byte[].class, String.class);
        method.setAccessible(true);
        synchronized (store) {
            method.invoke(store, name, source, id);
        }
    }

    private static Set<String> expectedMembers(JSONObject manifest, String stage, String channel) throws Exception {
        JSONArray array = manifest.getJSONObject(stage).getJSONArray(channel);
        Set<String> result = new HashSet<>();
        for (int i=0; i<array.length(); i++) assertTrue(result.add(array.getString(i)));
        return result;
    }

    private static Set<String> members(ServerConnectionInfo connection, String channel) throws Exception {
        ChannelInfo info = connection.getApiInstance().getChannelInfo(channel, null, null)
                .get(5, TimeUnit.SECONDS);
        Set<String> result = new HashSet<>();
        for (NickWithPrefix member : info.getMembers()) {
            assertNotNull("Missing member nick in " + channel, member.getNick());
            assertTrue("Duplicate member in " + channel, result.add(member.getNick()));
        }
        return result;
    }

    private static boolean rosterMatches(ServerConnectionInfo connection, JSONObject manifest, String stage)
            throws Exception {
        for (String channel : CHANNELS) {
            if (!connection.hasChannel(channel) ||
                    !members(connection, channel).equals(expectedMembers(manifest, stage, channel))) return false;
        }
        return true;
    }

    @Test public void benchmark() throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context app = inst.getTargetContext();
        boolean scripts = Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("scripts","false"));
        boolean background = Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("background","false"));
        boolean v2 = Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("v2","false"));
        int events = Integer.parseInt(InstrumentationRegistry.getArguments().getString("events","120"));
        assertTrue(events >= 16 && events <= 10000);
        String encodedManifest = InstrumentationRegistry.getArguments().getString("manifest");
        assertNotNull("Host expectation manifest missing", encodedManifest);
        JSONObject manifest = new JSONObject(new String(android.util.Base64.decode(encodedManifest,
                android.util.Base64.DEFAULT), StandardCharsets.UTF_8));
        Map<Integer,String> expected = new HashMap<>();
        for (String channel : CHANNELS) {
            JSONArray messages = manifest.getJSONObject("messages").getJSONArray(channel);
            for (int i=0; i<messages.length(); i++) {
                int number = messages.getInt(i);
                assertTrue(number >= 0 && number < events);
                assertNull("Duplicate expected message number", expected.put(number, channel));
            }
        }
        assertFalse("Empty workload message expectation", expected.isEmpty());
        int fixturePort = Integer.parseInt(InstrumentationRegistry.getArguments().getString("fixturePort", "0"));
        assertTrue("Fixture port missing", fixturePort >= 1024 && fixturePort <= 65535);
        io.mrarm.irc.util.DiagnosticLog.setEnabled(app, true);
        ServerConfigManager configs = ServerConfigManager.getInstance(app);
        // The freshly cleared emulator may contain the built-in starter server.
        // Create the fixture via the same validated persistence API used by the app.
        for (ServerConfigData existing : configs.getServers()) {
            assertEquals("Unexpected pre-existing server in disposable test", "Simosnap", existing.name);
            configs.deleteServer(existing, false);
        }
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.fromString(NETWORK);
        config.name = "Synthetic IRC";
        // Emulator's documented alias for the host loopback interface.
        config.address = "10.0.2.2";
        config.port = fixturePort;
        config.ssl = false;
        config.charset = "UTF-8";
        config.nicks = Collections.singletonList("testclient");
        config.user = "fixture";
        config.realname = "Fixture client";
        config.autojoinChannels = new ArrayList<>(CHANNELS);
        config.hideJoinPartMessages = true;
        configs.saveServer(config);
        assertNotNull("Synthetic network saved",configs.findServer(config.uuid));
        assertEquals(1,configs.getServers().size());
        LuaScriptStore store = LuaScriptStore.get(app);
        assertTrue("Disposable test must start with no scripts", store.list().isEmpty());
        if (scripts) {
            importBenchmarkScript(inst, store, "automod_v4.lua", AUTO);
            assertEquals(1,store.list().size());
            store.enable(AUTO,Collections.singletonList(NETWORK),true,true,true,true);
        } else assertTrue(store.list().isEmpty());

        MainActivity activity = (MainActivity) inst.startActivitySync(new Intent(app,MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ServerConnectionInfo[] ref = new ServerConnectionInfo[1];
        inst.runOnMainSync(() -> ref[0] = ServerConnectionManager.getInstance(app).createConnection(config));
        ServerConnectionInfo connection = ref[0];
        await("IRC registration",30000,connection::isConnected);
        await("IRC joined channels and complete initial rosters",60000,
                () -> rosterMatches(connection, manifest, "initial"));
        inst.runOnMainSync(() -> activity.openServer(connection,CHANNEL));
        await("channel visible",20000,() -> visible(inst,activity,false));

        LuaScriptDispatcher dispatcher = LuaScriptDispatcher.get(app);
        LuaEngineMetrics metric = metrics(dispatcher);
        if (scripts) {
            // An event reply is not a readiness signal: scripts can load after the
            // initial IRC events and receive no callback before the workload gate.
            // Wait for the same conditions the dispatcher checks for command ingress.
            Field remoteField = LuaScriptDispatcher.class.getDeclaredField("remote");
            remoteField.setAccessible(true);
            Field subscriptionsField = LuaScriptDispatcher.class.getDeclaredField("subscriptions");
            subscriptionsField.setAccessible(true);
            LuaEventSubscriptions subscriptions = (LuaEventSubscriptions) subscriptionsField.get(dispatcher);
            try {
                await("Lua sandbox and AutoMod load acknowledgement",30000,() -> {
                    for (LuaScriptStore.Script script : store.list()) {
                        assertTrue("Script disabled during setup: "+script.name+" "+script.error,script.enabled);
                        assertTrue("Script setup error: "+script.name+" "+script.error,script.error.isEmpty());
                    }
                    return remoteField.get(dispatcher) != null &&
                            subscriptions.confirmed(AUTO,NETWORK);
                });
                assertTrue("AutoMod command subscription missing",subscriptions.accepts(AUTO,NETWORK,"command"));
            } catch (AssertionError failure) {
                write(app,"benchmark-setup-failure.json",new JSONObject()
                        .put("remote",remoteField.get(dispatcher)!=null)
                        .put("auto_confirmed",subscriptions.confirmed(AUTO,NETWORK))
                        .put("lua_counts",delta(new long[metric.snapshotCounts().length],metric.snapshotCounts(),
                                Arrays.stream(LuaEngineMetrics.Count.values()).map(Enum::name).toArray(String[]::new)))
                        .toString(2));
                throw failure;
            }
            // Real commands, unchanged Lua sources; committed storage proves they ran.
            inst.runOnMainSync(() -> assertTrue(dispatcher.onCommand(connection,CHANNEL,"mod canali add #bench")));
            await("AutoMod scope committed",20000,() -> {
                LuaScriptStorage.Snapshot state=store.storageRevision(AUTO,NETWORK,null,
                        System.currentTimeMillis()/1000,false,CHANNEL,"","");
                return "1".equals(state.value("v4.channel")) &&
                        state.value("v4.config") != null && state.value("v4.config").startsWith(NETWORK+"\t1\t");
            });
            assertEquals("Unexpected script registered", 1, store.list().size());
            // Only #bench may enter AutoMod's scope.
            LuaScriptStorage.Snapshot state=store.storageRevision(AUTO,NETWORK,null,
                    System.currentTimeMillis()/1000,false,CHANNEL,"mod whitelist list","");
            assertEquals("AutoMod scope count", "1", state.value("v4.channel.count"));
            assertEquals("AutoMod target", CHANNEL, state.value("v4.channel.only"));
            for (String channel : CHANNELS) {
                LuaScriptStorage.Snapshot scope=store.storageRevision(AUTO,NETWORK,null,
                        System.currentTimeMillis()/1000,false,channel,"","");
                assertEquals("AutoMod scope " + channel, CHANNEL.equals(channel) ? "1" : "0",
                        scope.value("v4.channel"));
            }
        }

        MessageStorageApi storage = connection.getApiInstance().getMessageStorageApi();
        Map<Integer,String> observed = new ConcurrentHashMap<>();
        Map<Integer,Long> observedTimes = new ConcurrentHashMap<>();
        Map<Integer,Long> observedNanos = new ConcurrentHashMap<>();
        Map<Integer,long[]> decisions = new ConcurrentHashMap<>();
        java.util.concurrent.atomic.AtomicInteger decisionDuplicates = new java.util.concurrent.atomic.AtomicInteger();
        if(v2 && scripts) LuaScriptDispatcher.benchmarkCompletion=(script,channel,event,text,elapsed)->{
            if(!AUTO.equals(script)||!CHANNEL.equals(channel)||!"message".equals(event)||text==null)return;
            Matcher match=TEXT.matcher(text);
            if(!match.matches())return;
            int number=Integer.parseInt(match.group(1));
            if(decisions.putIfAbsent(number,new long[]{elapsed,SystemClock.elapsedRealtimeNanos()})!=null)
                decisionDuplicates.incrementAndGet();
        };
        java.util.concurrent.atomic.AtomicInteger duplicates = new java.util.concurrent.atomic.AtomicInteger();
        MessageListener listener = (channel,message,id) -> {
            Integer number=index(message);
            if(number!=null) {
                if(observed.putIfAbsent(number,channel)!=null) duplicates.incrementAndGet();
                else { observedTimes.put(number,SystemClock.elapsedRealtime()); observedNanos.put(number,SystemClock.elapsedRealtimeNanos()); }
            }
        };
        for (String channel : CHANNELS)
            storage.subscribeChannelMessages(channel,listener,null,null).get(10,TimeUnit.SECONDS);
        if(background) inst.runOnMainSync(() -> assertTrue(activity.moveTaskToBack(true)));
        await("requested visibility",15000,() -> visible(inst,activity,background));
        // Diagnostics are for setup only; exclude their I/O from measured CPU.
        io.mrarm.irc.util.DiagnosticLog.setEnabled(app, false);
        // Let initialization, storage commands and the visibility transition settle.
        SystemClock.sleep(3000);
        long[] luaBefore=metric.snapshotCounts(), historyBefore=SQLiteMessageStorageApi.performanceCounters();
        long[] autoStorageBefore=LuaAutoModStorage.performanceCounters();
        long baselinePending=pendingProxy(luaBefore), peakPending=0;
        long[] identityBefore=IdentityCollector.performanceCounters(app), archiveBefore=IdentityArchive.performanceStats(app);
        write(app,"benchmark-ready",Long.toString(Os.sysconf(OsConstants._SC_CLK_TCK)));
        File finished=new File(app.getFilesDir(),"benchmark-finished");
        long deadline=SystemClock.elapsedRealtime()+600000;
        while(!finished.isFile() && SystemClock.elapsedRealtime()<deadline) {
            assertTrue("Connection lost during workload",connection.isConnected());
            assertTrue("Unexpected foreground/background transition",visible(inst,activity,background));
            if(v2 && scripts) peakPending=Math.max(peakPending,pendingProxy(metric.snapshotCounts())-baselinePending);
            // Avoid repeatedly waking the main thread ten times each second.
            SystemClock.sleep(1000);
        }
        assertTrue("Host workload timeout",finished.isFile());
        // Host measures ten seconds of recovery before signalling completion.
        try {
            await("all numbered chat messages observed",30000,() -> observed.keySet().containsAll(expected.keySet()));
            await("final channel membership",30000,() -> rosterMatches(connection, manifest, "final"));
            if(v2 && scripts) await("AutoMod decisions",60000,() -> decisions.keySet().containsAll(expected.keySet()));
        } catch (AssertionError failure) {
            // Preserve evidence at the original deadline, without relaxing the gate.
            Set<Integer> missing=new TreeSet<>(expected.keySet());
            missing.removeAll(observed.keySet());
            JSONObject progress=new JSONObject()
                    .put("failure",failure.getMessage())
                    .put("events_expected",events)
                    .put("numbered_messages_expected",expected.size())
                    .put("numbered_messages_observed",observed.size())
                    .put("automod_v2_decisions_observed",decisions.size())
                    .put("missing_message_numbers",new JSONArray(missing))
                    .put("live_duplicates",duplicates.get())
                    .put("connected",connection.isConnected())
                    .put("history_delta",delta(historyBefore,SQLiteMessageStorageApi.performanceCounters(),
                            new String[]{"transactions","rows","batches","rollbacks","barriers_requested",
                                    "barriers_completed","waits"}))
                    .put("lua_delta",delta(luaBefore,metric.snapshotCounts(),
                            Arrays.stream(LuaEngineMetrics.Count.values()).map(Enum::name).toArray(String[]::new)));
            // Snapshot all threads before attempting storage reads: this preserves lock
            // owners and the IRC reader's stack even if the storage worker is blocked.
            JSONArray threads=new JSONArray();
            for (Map.Entry<Thread,StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
                JSONArray stack=new JSONArray();
                for (StackTraceElement frame : entry.getValue()) stack.put(frame.toString());
                threads.put(new JSONObject().put("name",entry.getKey().getName())
                        .put("state",entry.getKey().getState().toString()).put("stack",stack));
            }
            progress.put("threads_at_timeout",threads);
            write(app,"benchmark-result.json",progress.toString(2));
            // Query each history independently with a bound; a stuck storage executor
            // must not erase the original failure or prevent collecting the artifact.
            JSONObject historyProbe=new JSONObject();
            for (String channel : CHANNELS) {
                try {
                    MessageList page=storage.getMessages(channel,200,new MessageFilterOptions(),null,null,null)
                            .get(5,TimeUnit.SECONDS);
                    JSONArray numbers=new JSONArray();
                    for (MessageInfo message : page.getMessages()) {
                        Integer number=index(message);
                        if (number!=null) numbers.put(number);
                    }
                    historyProbe.put(channel,new JSONObject().put("recent_numbers",numbers)
                            .put("has_older",page.getOlder()!=null));
                } catch (Exception error) {
                    historyProbe.put(channel,new JSONObject().put("error",error.toString()));
                }
            }
            progress.put("history_probe",historyProbe);
            write(app,"benchmark-result.json",progress.toString(2));
            throw failure;
        }
        assertEquals("Lost, unexpected or misrouted live messages",expected,observed);
        assertEquals("Duplicate live delivery",0,duplicates.get());
        assertTrue(connection.isConnected());
        assertTrue(visible(inst,activity,background));

        Map<Integer,String> persisted=new HashMap<>();
        int persistedDuplicates=0;
        JSONObject channelsReport=new JSONObject();
        for (String channel : CHANNELS) {
            MessageListAfterIdentifier after=null;
            do {
                MessageList page=storage.getMessages(channel,200,new MessageFilterOptions(),after,null,null)
                        .get(20,TimeUnit.SECONDS);
                for(MessageInfo m:page.getMessages()) {
                    Integer number=index(m);
                    if(number!=null && persisted.putIfAbsent(number,channel)!=null) persistedDuplicates++;
                }
                after=page.getOlder();
            } while(after!=null);
            Set<String> actual=members(connection,channel);
            assertEquals("Final roster " + channel,expectedMembers(manifest,"final",channel),actual);
            channelsReport.put(channel,new JSONObject()
                    .put("expected_messages",Collections.frequency(expected.values(),channel))
                    .put("observed_messages",Collections.frequency(observed.values(),channel))
                    .put("persisted_messages",Collections.frequency(persisted.values(),channel))
                    .put("initial_members",expectedMembers(manifest,"initial",channel).size())
                    .put("final_members",actual.size()));
        }
        long[] luaAfter=metric.snapshotCounts();
        String[] names=Arrays.stream(LuaEngineMetrics.Count.values()).map(Enum::name).toArray(String[]::new);
        JSONObject report=new JSONObject();
        report.put("events_expected",events);
        report.put("numbered_messages_expected",expected.size());
        report.put("numbered_messages_observed",observed.size());
        report.put("numbered_messages_persisted",persisted.size());
        report.put("persisted_duplicates",persistedDuplicates);
        report.put("lua_delta",delta(luaBefore,luaAfter,names));
        report.put("automod_storage_delta",delta(autoStorageBefore,LuaAutoModStorage.performanceCounters(),
                new String[]{"buffered_events","flushed_samples","flush_transactions","immediate_transactions"}));
        report.put("lua_lifetime_diagnostics",new org.json.JSONArray(Arrays.asList(metric.lines())));
        report.put("history_delta",delta(historyBefore,SQLiteMessageStorageApi.performanceCounters(),
                new String[]{"transactions","rows","batches","rollbacks","barriers_requested","barriers_completed","waits"}));
        report.put("identity_delta",IdentityCollector.performanceDelta(identityBefore,IdentityCollector.performanceCounters(app)));
        report.put("identity_archive_delta",delta(archiveBefore,IdentityArchive.performanceStats(app),null));
        if(!observedTimes.isEmpty()) report.put("observed_span_ms",
                Collections.max(observedTimes.values())-Collections.min(observedTimes.values()));
        report.put("channels",channelsReport);
        report.put("harvester_enabled",false);
        report.put("automod_channel",scripts ? CHANNEL : JSONObject.NULL);
        if(v2 && scripts) {
            JSONArray latencies=new JSONArray();
            for(Integer number:new TreeSet<>(decisions.keySet())) {
                long[] sample=decisions.get(number);
                Long observedAt=observedNanos.get(number);
                JSONObject entry=new JSONObject().put("number",number)
                        .put("dispatcher_to_completion_ms",sample[0]/1000000.0)
                        .put("completed_elapsed_ns",sample[1]);
                if(observedAt!=null)entry.put("history_notification_to_completion_ms",(sample[1]-observedAt)/1000000.0);
                latencies.put(entry);
            }
            report.put("automod_v2_completion_samples",latencies);
            report.put("automod_v2_duplicate_completions",decisionDuplicates.get());
            report.put("automod_v2_pending_proxy_peak_sampled_1s",peakPending);
            report.put("automod_v2_pending_proxy_final",pendingProxy(luaAfter)-baselinePending);
        }
        write(app,"benchmark-result.json",report.toString(2));
        if(v2 && scripts) assertEquals("Duplicate AutoMod completion",0,decisionDuplicates.get());
        assertEquals("Lost or unexpected persisted messages",expected,persisted);
        assertEquals("Duplicate persisted messages",0,persistedDuplicates);
        JSONObject lua=report.getJSONObject("lua_delta");
        assertEquals("Unexpected journal writing",0,lua.getLong("JOURNAL_WRITE"));
        if(scripts) {
            assertEquals(1, store.list().size());
            assertTrue("No AutoMod durable work",lua.getLong("INBOX_WRITTEN")>0);
            assertTrue("No Lua callbacks completed",lua.getLong("COMPLETED")>0);
            for(String error:Arrays.asList("INPUT_FULL","POST_FAILED","SLOT_FULL","IPC_FAILED",
                    "CALLBACK_FAILED","INBOX_FAILURE","JOURNAL_FAILURE","SANDBOX_EXIT"))
                assertEquals(error,0,lua.getLong(error));
            for(LuaScriptStore.Script s:store.list()) {
                assertTrue(s.enabled);
                assertTrue("Script error: "+s.name+" "+s.error,s.error.isEmpty());
            }
        } else {
            assertTrue(store.list().isEmpty());
            assertEquals("Unexpected Lua callback",0,lua.getLong("COMPLETED"));
        }
        for (String channel : CHANNELS)
            storage.unsubscribeChannelMessages(channel,listener,null,null).get(10,TimeUnit.SECONDS);
        LuaScriptDispatcher.benchmarkCompletion=null;
    }
}
