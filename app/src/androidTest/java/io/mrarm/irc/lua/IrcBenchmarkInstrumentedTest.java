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

/** Disposable emulator only. No hooks or permissions in the shipped app. */
@RunWith(AndroidJUnit4.class)
public class IrcBenchmarkInstrumentedTest {
    private static final String NETWORK = "2598f719-dfb6-4bad-a69f-ff78cecb9315";
    private static final String AUTO = "31f369c3-a99f-4ce1-bd2c-5b5d984b24ab";
    private static final String HARVEST = "32f369c3-a99f-4ce1-bd2c-5b5d984b24ab";
    private static final String CHANNEL = "#bench";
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

    @Test public void benchmark() throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        Context app = inst.getTargetContext();
        boolean scripts = Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("scripts","false"));
        boolean background = Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("background","false"));
        int events = Integer.parseInt(InstrumentationRegistry.getArguments().getString("events","480"));
        assertTrue(events >= 16 && events <= 10000);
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
        config.autojoinChannels = Collections.singletonList(CHANNEL);
        config.hideJoinPartMessages = true;
        configs.saveServer(config);
        assertNotNull("Synthetic network saved",configs.findServer(config.uuid));
        assertEquals(1,configs.getServers().size());
        LuaScriptStore store = LuaScriptStore.get(app);
        assertTrue("Disposable test must start with no scripts", store.list().isEmpty());
        if (scripts) {
            importBenchmarkScript(inst, store, "automod_v4.lua", AUTO);
            importBenchmarkScript(inst, store, "harvester.lua", HARVEST);
            assertEquals(2,store.list().size());
            store.enable(AUTO,Collections.singletonList(NETWORK),true,true,true,true);
            store.enable(HARVEST,Collections.singletonList(NETWORK),false,true,false,true);
        } else assertTrue(store.list().isEmpty());

        MainActivity activity = (MainActivity) inst.startActivitySync(new Intent(app,MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        ServerConnectionInfo[] ref = new ServerConnectionInfo[1];
        inst.runOnMainSync(() -> ref[0] = ServerConnectionManager.getInstance(app).createConnection(config));
        ServerConnectionInfo connection = ref[0];
        await("IRC registration",30000,connection::isConnected);
        await("IRC channel joined",30000,() -> connection.hasChannel(CHANNEL));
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
                await("Lua sandbox and both script load acknowledgements",30000,() -> {
                    for (LuaScriptStore.Script script : store.list()) {
                        assertTrue("Script disabled during setup: "+script.name+" "+script.error,script.enabled);
                        assertTrue("Script setup error: "+script.name+" "+script.error,script.error.isEmpty());
                    }
                    return remoteField.get(dispatcher) != null &&
                            subscriptions.confirmed(AUTO,NETWORK) &&
                            subscriptions.confirmed(HARVEST,NETWORK);
                });
                assertTrue("AutoMod command subscription missing",subscriptions.accepts(AUTO,NETWORK,"command"));
                assertTrue("Harvester command subscription missing",subscriptions.accepts(HARVEST,NETWORK,"command"));
            } catch (AssertionError failure) {
                write(app,"benchmark-setup-failure.json",new JSONObject()
                        .put("remote",remoteField.get(dispatcher)!=null)
                        .put("auto_confirmed",subscriptions.confirmed(AUTO,NETWORK))
                        .put("harvester_confirmed",subscriptions.confirmed(HARVEST,NETWORK))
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
            inst.runOnMainSync(() -> assertTrue(dispatcher.onCommand(connection,CHANNEL,"harvester add #bench")));
            await("Harvester channel saved",20000,() -> "0;#bench".equals(store.storageRevision(HARVEST,NETWORK,null,
                    System.currentTimeMillis()/1000,false,CHANNEL,"","").value("h.cfg."+NETWORK)));
            inst.runOnMainSync(() -> assertTrue(dispatcher.onCommand(connection,CHANNEL,"harvester on")));
            await("Harvester enabled",20000,() -> "1;#bench".equals(store.storageRevision(HARVEST,NETWORK,null,
                    System.currentTimeMillis()/1000,false,CHANNEL,"","").value("h.cfg."+NETWORK)));
        }

        MessageStorageApi storage = connection.getApiInstance().getMessageStorageApi();
        Set<Integer> expected = new HashSet<>();
        for(int i=0;i<events;i++) if(i%16<14) expected.add(i);
        Map<Integer,Long> observed = new ConcurrentHashMap<>();
        java.util.concurrent.atomic.AtomicInteger duplicates = new java.util.concurrent.atomic.AtomicInteger();
        MessageListener listener = (channel,message,id) -> {
            Integer number=index(message);
            if(number!=null && observed.putIfAbsent(number,SystemClock.elapsedRealtime())!=null)
                duplicates.incrementAndGet();
        };
        storage.subscribeChannelMessages(CHANNEL,listener,null,null).get(10,TimeUnit.SECONDS);
        if(background) inst.runOnMainSync(() -> assertTrue(activity.moveTaskToBack(true)));
        await("requested visibility",15000,() -> visible(inst,activity,background));
        // Diagnostics are for setup only; exclude their I/O from measured CPU.
        io.mrarm.irc.util.DiagnosticLog.setEnabled(app, false);
        // Let initialization, storage commands and the visibility transition settle.
        SystemClock.sleep(3000);
        long[] luaBefore=metric.snapshotCounts(), historyBefore=SQLiteMessageStorageApi.performanceCounters();
        long[] identityBefore=IdentityCollector.performanceCounters(app), archiveBefore=IdentityArchive.performanceStats(app);
        write(app,"benchmark-ready",Long.toString(Os.sysconf(OsConstants._SC_CLK_TCK)));
        File finished=new File(app.getFilesDir(),"benchmark-finished");
        await("host workload complete",600000,() -> {
            assertTrue("Connection lost during workload",connection.isConnected());
            assertTrue("Unexpected foreground/background transition",visible(inst,activity,background));
            return finished.isFile();
        });
        await("all numbered chat messages observed",30000,() -> observed.keySet().containsAll(expected));
        // Fixed post-load drain, excluded from host load CPU interval.
        SystemClock.sleep(10000);
        assertEquals(expected,observed.keySet());
        assertEquals("Duplicate live delivery",0,duplicates.get());
        assertTrue(connection.isConnected());
        assertTrue(visible(inst,activity,background));

        Set<Integer> persisted=new HashSet<>();
        int persistedDuplicates=0;
        MessageListAfterIdentifier after=null;
        do {
            MessageList page=storage.getMessages(CHANNEL,200,new MessageFilterOptions(),after,null,null)
                    .get(20,TimeUnit.SECONDS);
            for(MessageInfo m:page.getMessages()) {
                Integer number=index(m);
                if(number!=null && !persisted.add(number)) persistedDuplicates++;
            }
            after=page.getOlder();
        } while(after!=null);
        long[] luaAfter=metric.snapshotCounts();
        String[] names=Arrays.stream(LuaEngineMetrics.Count.values()).map(Enum::name).toArray(String[]::new);
        JSONObject report=new JSONObject();
        report.put("events_expected",events);
        report.put("numbered_messages_expected",expected.size());
        report.put("numbered_messages_observed",observed.size());
        report.put("numbered_messages_persisted",persisted.size());
        report.put("persisted_duplicates",persistedDuplicates);
        report.put("lua_delta",delta(luaBefore,luaAfter,names));
        report.put("lua_lifetime_diagnostics",new org.json.JSONArray(Arrays.asList(metric.lines())));
        report.put("history_delta",delta(historyBefore,SQLiteMessageStorageApi.performanceCounters(),
                new String[]{"transactions","rows","batches","rollbacks","barriers_requested","barriers_completed","waits"}));
        report.put("identity_delta",IdentityCollector.performanceDelta(identityBefore,IdentityCollector.performanceCounters(app)));
        report.put("identity_archive_delta",delta(archiveBefore,IdentityArchive.performanceStats(app),null));
        if(!observed.isEmpty()) report.put("observed_span_ms",Collections.max(observed.values())-Collections.min(observed.values()));
        write(app,"benchmark-result.json",report.toString(2));
        assertEquals("Lost or unexpected persisted messages",expected,persisted);
        assertEquals("Duplicate persisted messages",0,persistedDuplicates);
        if(scripts) {
            JSONObject lua=report.getJSONObject("lua_delta");
            assertTrue("No AutoMod durable work",lua.getLong("INBOX_WRITTEN")>0);
            assertTrue("No Harvester journal work",lua.getLong("JOURNAL_WRITE")>0);
            assertTrue("No Lua callbacks completed",lua.getLong("COMPLETED")>0);
            for(String error:Arrays.asList("INPUT_FULL","POST_FAILED","SLOT_FULL","IPC_FAILED",
                    "CALLBACK_FAILED","INBOX_FAILURE","JOURNAL_FAILURE","SANDBOX_EXIT"))
                assertEquals(error,0,lua.getLong(error));
            for(LuaScriptStore.Script s:store.list()) {
                assertTrue(s.enabled);
                assertTrue("Script error: "+s.name+" "+s.error,s.error.isEmpty());
            }
        }
        storage.unsubscribeChannelMessages(CHANNEL,listener,null,null).get(10,TimeUnit.SECONDS);
    }
}
