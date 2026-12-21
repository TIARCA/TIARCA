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
import org.junit.Rule;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;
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
    private LuaScriptStore evidenceStore;
    private LuaScriptDispatcher evidenceDispatcher;
    private long evidenceStartWall;
    private String evidenceStage = "before_setup";
    private final JSONArray setupTimeline = new JSONArray();
    private String lastSetupState = "";

    private static final class ScopeState {
        String wire;
        final List<String> channels=new ArrayList<>();
    }

    /** Inspect committed rows without creating or replacing a pending decision. */
    private static ScopeState readAutoModScope(LuaScriptStore store) throws Exception {
        Field field=LuaScriptStore.class.getDeclaredField("autoModStorage");
        field.setAccessible(true);
        synchronized(store){
            LuaAutoModStorage storage=(LuaAutoModStorage)field.get(store);
            synchronized(storage){
                android.database.sqlite.SQLiteDatabase db=storage.getReadableDatabase();
                ScopeState result=new ScopeState();
                try(android.database.Cursor c=db.rawQuery(
                        "SELECT wire FROM mod_config WHERE script=? AND server=?",
                        new String[]{AUTO,NETWORK})){
                    if(c.moveToFirst())result.wire=c.getString(0);
                }
                try(android.database.Cursor c=db.rawQuery(
                        "SELECT channel FROM mod_channels WHERE script=? AND server=? ORDER BY channel",
                        new String[]{AUTO,NETWORK})){
                    while(c.moveToNext())result.channels.add(c.getString(0));
                }
                return result;
            }
        }
    }

    // These are synthetic benchmark scripts and network IDs. No chat content is recorded.
    private void recordSetupState(String stage) throws Exception {
        evidenceStage = stage;
        LuaScriptStore.Script script = evidenceStore == null ? null : evidenceStore.find(AUTO);
        JSONObject state = new JSONObject().put("stage",stage).put("store_available",evidenceStore != null)
                .put("script_present",evidenceStore == null ? JSONObject.NULL : script != null);
        if (script != null) {
            state.put("enabled",script.enabled).put("network_approved",script.serverIds.contains(NETWORK))
                    .put("storage_allowed",script.allowStorage).put("script_error",script.error);
        }
        String fingerprint=state.toString();
        if (!fingerprint.equals(lastSetupState) && setupTimeline.length()<100) {
            state.put("wall_time_ms",System.currentTimeMillis())
                    .put("elapsed_realtime_ms",SystemClock.elapsedRealtime());
            setupTimeline.put(state);
            lastSetupState=fingerprint;
        }
    }

    private JSONObject setupFailure(Throwable failure) throws Exception {
        recordSetupState(evidenceStage);
        JSONObject report=new JSONObject().put("failure_class",failure.getClass().getName())
                .put("failure_message",String.valueOf(failure.getMessage()))
                .put("stage",evidenceStage).put("test_start_wall_ms",evidenceStartWall)
                .put("captured_wall_ms",System.currentTimeMillis())
                .put("script_network_id",NETWORK).put("script_id",AUTO)
                .put("sampled_setup_states",setupTimeline);
        if (evidenceDispatcher != null) {
            try {
                Field remote=LuaScriptDispatcher.class.getDeclaredField("remote");
                remote.setAccessible(true);
                report.put("sandbox_remote_connected",remote.get(evidenceDispatcher)!=null);
                Field field=LuaScriptDispatcher.class.getDeclaredField("subscriptions");
                field.setAccessible(true);
                LuaEventSubscriptions subs=(LuaEventSubscriptions)field.get(evidenceDispatcher);
                report.put("subscription_confirmed",subs.confirmed(AUTO,NETWORK))
                        .put("command_subscription",subs.accepts(AUTO,NETWORK,"command"));
                long[] counts=metrics(evidenceDispatcher).snapshotCounts();
                report.put("lua_counts",delta(new long[counts.length],counts,
                        Arrays.stream(LuaEngineMetrics.Count.values()).map(Enum::name).toArray(String[]::new)));
            } catch (Exception error) {
                report.put("dispatcher_diagnostic_error",error.getClass().getName());
            }
        }
        JSONArray exits=new JSONArray();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                android.app.ActivityManager manager=(android.app.ActivityManager)
                        InstrumentationRegistry.getInstrumentation().getTargetContext()
                                .getSystemService(Context.ACTIVITY_SERVICE);
                for (android.app.ApplicationExitInfo exit : manager.getHistoricalProcessExitReasons(null,0,40)) {
                    String process=exit.getProcessName();
                    if (process != null && process.contains(":lua_sandbox")
                            && exit.getTimestamp()>=evidenceStartWall) {
                        exits.put(new JSONObject().put("process",process).put("pid",exit.getPid())
                                .put("timestamp_ms",exit.getTimestamp()).put("reason",exit.getReason())
                                .put("status",exit.getStatus()).put("importance",exit.getImportance()));
                    }
                }
                report.put("sandbox_exit_history_queried",true);
            } catch (Exception error) {
                report.put("sandbox_exit_history_queried",false)
                        .put("sandbox_exit_history_error",error.getClass().getName());
            }
        } else report.put("sandbox_exit_history_queried",false)
                .put("sandbox_exit_history_error","unsupported_android_version");
        // An empty history means no matching record was available, not that no exit occurred.
        report.put("sandbox_exits_since_test_start",exits);
        return report;
    }

    @Rule public final TestWatcher setupDiagnostics = new TestWatcher() {
        @Override protected void failed(Throwable failure, Description description) {
            try {
                Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
                write(app,"benchmark-setup-failure.json",setupFailure(failure).toString(2));
            } catch (Exception diagnosticError) {
                // Preserve the original test failure.
                failure.addSuppressed(diagnosticError);
            }
        }
    };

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

    @Test public void setupDiagnosticsSelfTest() throws Throwable {
        Instrumentation inst=InstrumentationRegistry.getInstrumentation();
        Context app=inst.getTargetContext();
        evidenceStartWall=System.currentTimeMillis();
        evidenceStore=LuaScriptStore.get(app);
        assertTrue("Diagnostic self-test requires cleared app data",evidenceStore.list().isEmpty());
        recordSetupState("store_loaded");
        importBenchmarkScript(inst,evidenceStore,"automod_v4.lua",AUTO);
        recordSetupState("script_imported");
        evidenceStore.fail(AUTO,"synthetic setup failure");
        recordSetupState("scope_commit");
        final java.io.IOException expected;
        try {
            evidenceStore.storageRevision(AUTO,NETWORK,null,System.currentTimeMillis()/1000,
                    false,CHANNEL,"","");
            throw new AssertionError("Disabled script must reject storage");
        } catch (java.io.IOException error) {
            expected=error;
        }
        try {
            setupDiagnostics.apply(new org.junit.runners.model.Statement() {
                @Override public void evaluate() throws Throwable { throw expected; }
            },Description.createTestDescription(getClass(),"syntheticSetupFailure")).evaluate();
            fail("The original failure must be propagated");
        } catch (java.io.IOException error) {
            assertSame(expected,error);
        }
        JSONObject report=new JSONObject(new String(Files.readAllBytes(
                new File(app.getFilesDir(),"benchmark-setup-failure.json").toPath()),
                StandardCharsets.UTF_8));
        assertEquals("scope_commit",report.getString("stage"));
        assertEquals("java.io.IOException",report.getString("failure_class"));
        JSONArray states=report.getJSONArray("sampled_setup_states");
        JSONObject last=states.getJSONObject(states.length()-1);
        assertTrue(last.getBoolean("store_available"));
        assertTrue(last.getBoolean("script_present"));
        assertFalse(last.getBoolean("enabled"));
        assertFalse(last.getBoolean("network_approved"));
        assertFalse(last.getBoolean("storage_allowed"));
        assertEquals("synthetic setup failure",last.getString("script_error"));
        assertTrue(report.has("sandbox_exit_history_queried"));
        assertTrue(report.has("sandbox_exits_since_test_start"));
    }

    @Test public void benchmark() throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context app = inst.getTargetContext();
        evidenceStartWall=System.currentTimeMillis();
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
        evidenceStore=store;
        recordSetupState("store_loaded");
        assertTrue("Disposable test must start with no scripts", store.list().isEmpty());
        if (scripts) {
            importBenchmarkScript(inst, store, "automod_v4.lua", AUTO);
            assertEquals(1,store.list().size());
            recordSetupState("script_imported");
            store.enable(AUTO,Collections.singletonList(NETWORK),true,true,true,true);
            recordSetupState("script_enabled");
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
        evidenceDispatcher=dispatcher;
        recordSetupState("dispatcher_created");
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
                    recordSetupState("sandbox_readiness");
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
            recordSetupState("before_scope_command");
            inst.runOnMainSync(() -> assertTrue(dispatcher.onCommand(connection,CHANNEL,"mod canali add #bench")));
            await("AutoMod scope committed",20000,() -> {
                recordSetupState("scope_commit");
                ScopeState scope=readAutoModScope(store);
                return scope.wire!=null && scope.wire.startsWith(NETWORK+"\t1\t") &&
                        scope.channels.equals(Collections.singletonList(CHANNEL));
            });
            assertEquals("Unexpected script registered", 1, store.list().size());
            ScopeState scope=readAutoModScope(store);
            assertEquals("AutoMod scope count",1,scope.channels.size());
            assertEquals("AutoMod target",CHANNEL,scope.channels.get(0));
            for(String channel:CHANNELS)
                assertEquals("AutoMod scope "+channel,CHANNEL.equals(channel),scope.channels.contains(channel));
        }

        recordSetupState("workload_preparation");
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
        recordSetupState("workload");
        // Diagnostics are for setup only; exclude their I/O from measured CPU.
        io.mrarm.irc.util.DiagnosticLog.setEnabled(app, false);
        // Let initialization, storage commands and the visibility transition settle.
        SystemClock.sleep(3000);
        long[] luaBefore=metric.snapshotCounts(), historyBefore=SQLiteMessageStorageApi.performanceCounters();
        long[] autoStorageBefore=store.autoModStorageCounters();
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
        report.put("automod_storage_delta",delta(autoStorageBefore,store.autoModStorageCounters(),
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
