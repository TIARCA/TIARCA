package io.mrarm.irc.lua;
import static io.mrarm.irc.lua.LuaModerationPolicy.*;
import static io.mrarm.irc.util.ChannelOperatorUtils.*;
import static io.mrarm.irc.lua.LuaScriptJournal.planEnd;
import static io.mrarm.irc.lua.LuaScriptJournal.planAt;
import io.mrarm.irc.dialog.OperatorCommandComposer;
import io.mrarm.irc.dialog.OperatorCommandComposer.Dialect;
import io.mrarm.irc.lua.LuaEngineMetrics.Cpu;
import io.mrarm.chatlib.irc.IrcIdentityCache.Identity;
import io.mrarm.chatlib.dto.MessageInfo.MessageType;
import io.mrarm.irc.lua.LuaAutoModEffectQueue.Entry;
import io.mrarm.irc.lua.LuaModerationPacer.Slot;
import android.graphics.Rect;
import android.widget.Toast;
import android.widget.Button;
import android.widget.ListView;
import android.view.ViewGroup;
import androidx.appcompat.app.AlertDialog;
import android.widget.LinearLayout;
import java.util.Objects;
import io.mrarm.irc.lua.LuaAutoModInbox.Row;
import io.mrarm.irc.lua.LuaDispatchSlots.Ticket;
import io.mrarm.irc.lua.LuaScriptStore.Script;
import io.mrarm.irc.lua.LuaScriptStorage.Snapshot;
import android.util.Log;
import androidx.appcompat.widget.AppCompatButton;
import android.app.Activity;
import android.database.sqlite.SQLiteException;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static io.mrarm.irc.lua.LuaEngineMetrics.Count.*;
import static io.mrarm.irc.lua.LuaDiagnosticService.*;

import android.content.ComponentName;
import android.content.ContentValues;
import io.mrarm.irc.util.SimosnapAvatarLoader;
import io.mrarm.irc.util.DiagnosticLog;
import java.util.function.BooleanSupplier;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;

import java.io.IOException;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.mrarm.chatlib.NoSuchChannelException;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import java.util.Date;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.ChannelModeMessageInfo;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import java.util.Arrays;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.R;
import io.mrarm.irc.BuildConfig;
import static io.mrarm.irc.R.string.*;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityCollector;
import io.mrarm.irc.util.WarningHelper;
import io.mrarm.irc.util.StyledAttributesHelper;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionManager;

/** Host gate: bounded IPC, explicit consent, target scope and send pacing. */
public final class LuaScriptDispatcher {
    // Installed only by instrumentation in a debuggable build; never stores IRC text.
    interface BenchmarkCompletion { void record(String script, String channel, String event, String text, long elapsedNanos); }
    static volatile BenchmarkCompletion benchmarkCompletion;
    private static LuaScriptDispatcher instance;
    private static final long SEND_INTERVAL_MS = 5000L;
    private static final long SERVER_INTERVAL_MS = 1500L;
    private static final long WHO_INTERVAL_MS = 60000L;
    private static final long TICK_INTERVAL_MS = 60000L;
    private static final long BIND_TIMEOUT_MS = 30000L;

    public static synchronized LuaScriptDispatcher get(Context context) {
        if (instance == null)
            instance = new LuaScriptDispatcher(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final LuaScriptStore store;
    // Generic journal; rules stay in Lua.
    private final LuaScriptJournal journal;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread ioThread = new HandlerThread("tiarca-lua-ipc");
    private final Handler io;
    private final AtomicInteger sequence = new AtomicInteger();
    private volatile String observationSession = UUID.randomUUID().toString();
    private final AtomicLong observationSequence = new AtomicLong();
    private final LuaDispatchSlots dispatchSlots = new LuaDispatchSlots();
    private final LuaEngineMetrics metrics = new LuaEngineMetrics();
    private volatile int perfRun;
    private final LuaAutoModInbox inbox;
    private final LuaScriptPolicyEpochs inboxPolicies = new LuaScriptPolicyEpochs();
    private String initializedSession;
    private final AtomicBoolean pumping=new AtomicBoolean();
    private final Map<String,LuaIdentityQuery> liveQueries=new ConcurrentHashMap<>();
    // Writer never blocks IRC producers.
    private final HandlerThread ingressThread=new HandlerThread("tiarca-lua-ingress");
    private final Handler writer;
    private final LuaIngressQueue ingress;
    static final long INGRESS_COALESCE_MS=300L;
    private static final long PUMP_COALESCE_MS=250L, DELETION_COALESCE_MS=250L, RECEIPT_COALESCE_MS=24L,
            JOURNAL_COALESCE_MS=1000L;
    private static final long AUTOMOD_SAMPLE_FLUSH_MS=30000L;
    // Owned by the Lua IPC worker.
    private boolean autoModSampleFlushScheduled;
    private final Runnable flushAutoModSamples=this::flushAutoModSamplesNow;
    private void flushAutoModSamplesNow() {
        autoModSampleFlushScheduled=false;
        try {
            synchronized(store) {
                long[] before=store.autoModStorageCounters();
                try {store.flushBufferedAutoModSamples();}
                finally {
                    long[] after=store.autoModStorageCounters();
                    metrics.add(STORAGE_TRANSACTION,after[2]+after[3]-before[2]-before[3]);
                }
            }
        }
        catch(IOException failure) {
            inboxError(failure);
            if(running) scheduleAutoModSampleFlush();
        }
    }
    private void scheduleAutoModSampleFlush() {
        if(!autoModSampleFlushScheduled && store.hasBufferedAutoModSamples())
            autoModSampleFlushScheduled=io.postDelayed(flushAutoModSamples,AUTOMOD_SAMPLE_FLUSH_MS);
    }
    private boolean postIngress(BooleanSupplier work){
        boolean background=Looper.myLooper()!=main.getLooper()&&Looper.myLooper()!=io.getLooper()&&
                Looper.myLooper()!=writer.getLooper();
        if(ingress.offer(work,background))return true;
        metrics.inc(INPUT_FULL);
        Log.e("TIARCA-Lua","Ingress unavailable; event not admitted");
        return false;
    }
    // Identity resolves off the IRC parser.
    private final LuaArchiveIdentity archiveIdentity = new LuaArchiveIdentity();
    // Worker-owned storage mirror.
    private final Map<String,Snapshot> sentStorage = new HashMap<>();
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final LuaEventSubscriptions subscriptions = new LuaEventSubscriptions();
    private final AtomicInteger identityEpoch = new AtomicInteger();
    // Main owns crash bookkeeping.
    private final LuaCrashTracker crashTracker = new LuaCrashTracker();
    private final Map<String, Long> lastScriptSend = new HashMap<>();
    private final Map<String, Long> lastServerSend = new HashMap<>();
    // Main owns only script-opened PVTs.
    private final LuaPrivateTabTracker privateTabs = new LuaPrivateTabTracker();
    private final Map<String, PrivateTabWatcher> privateTabWatchers = new HashMap<>();
    // Worker-owned bounded pacing.
    private final LuaModerationPacer moderationPacer = new LuaModerationPacer();
    private final LuaAutoModEffectQueue<AutoEffect> autoEffects=new LuaAutoModEffectQueue<>();
    // Worker spaces actual effects.
    private final LuaConsoleState console = new LuaConsoleState();
    // Main owns per-network restarts.
    private final Map<String, RestartBatch> restarts = new HashMap<>();
    private final Map<String, Long> lastWho = new HashMap<>();
    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            reconcileBinding();
            for (ServerConnectionInfo conn :
                    ServerConnectionManager.getInstance(context).getConnections()) {
                if (conn.isConnected())
                    enqueue("timer", conn.getUUID().toString(), "", "", "", "",
                            System.currentTimeMillis() / 1000);
            }
            io.post(LuaScriptDispatcher.this::maintainAutoModDatabases);
            main.postDelayed(this, TICK_INTERVAL_MS);
        }
    };
    private volatile Messenger remote;
    private boolean bound; // main thread only
    private volatile boolean running; // changed only on main; observed at message ingress
    private ServiceConnection binding; // main thread only, unique per attempt
    private final LuaSandboxRecovery recovery = new LuaSandboxRecovery();
    private final Runnable retrySandbox = this::reconcileBinding;
    private final Runnable bindTimeout = this::onBindTimeout;
    // Main-looper state.
    private LuaSandboxExit.Identity sandboxIdentity;
    private ExitCheck exitCheck;
    private long crashGeneration;
    private static final int EXIT_LOOKUP_ATTEMPTS = 4;
    private static final long EXIT_LOOKUP_DELAY_MS = 250L;

    private static final class ExitCheck {
        final LuaSandboxExit.Identity identity;
        final Pending active;
        final long observedAt;
        final long generation;

        ExitCheck(LuaSandboxExit.Identity identity, Pending active, long observedAt,
                  long generation) {
            this.identity = identity;
            this.active = active;
            this.observedAt = observedAt;
            this.generation = generation;
        }
    }
    private final Messenger replies = new Messenger(
            new Handler(Looper.getMainLooper(), this::handleReply));

    private static final class PrivateTabWatcher {
        final ServerConnectionInfo connection;
        final ServerConnectionInfo.ChannelListChangeListener listener;

        PrivateTabWatcher(ServerConnectionInfo connection,
                          ServerConnectionInfo.ChannelListChangeListener listener) {
            this.connection = connection;
            this.listener = listener;
        }
    }

    /** Shared raw event; materialize at dispatch. */
    private static final class EventInput {
        final String event,server,channel,nick,text,messageType,source,historyIdent,historyHost;
        final String[] sender;
        final LuaIdentityQuery query;
        final Object membership;
        final long time,generation,receivedNanos,receivedAt;
        final int epoch;
        final String anchor;
        String receipt;
        boolean recovered;

        EventInput(String event,String server,String channel,String nick,String text,String messageType,
                   long time,String source,String historyIdent,String historyHost,String[] sender,
                   LuaIdentityQuery query,Object membership,long generation,int epoch,
                   long receivedNanos,long receivedAt,String anchor){
            this.event=event;this.server=server;this.channel=channel;this.nick=nick;
            this.text=text;this.messageType=messageType;this.time=time;this.source=source;
            this.historyIdent=historyIdent;this.historyHost=historyHost;this.sender=sender;
            this.query=query;this.membership=membership;this.generation=generation;
            this.epoch=epoch;this.receivedNanos=receivedNanos;this.receivedAt=receivedAt;
            this.anchor=anchor;
        }

        Pending pending(Script script,Ticket slot,int policy,String deliveredText,long deliveredTime){
            Pending p=new Pending(script.id,server,channel,nick,event,true,generation,
                    "command".equals(event)?text:"identity".equals(event)?messageType:"",
                    "message".equals(event)||"identity".equals(event)?deliveredText:"",
                    deliveredTime,query);
            p.slot=slot;p.epoch=epoch;p.autoPolicy=policy;p.sourceId=source;p.recovered=recovered;
            p.scriptSnapshot=script;
            p.senderMembership=membership;p.archiveAnchor=anchor;p.receivedNanos=receivedNanos;
            return p;
        }
    }

    private static final class Pending {
        final String scriptId;
        final String server;
        final String channel;
        final String nick;
        final String event;
        final String commandText;
        final String eventText;
        final long eventTimestamp;
        final boolean isEvent;
        final long generation;
        final LuaIdentityQuery identityQuery;
        Script scriptSnapshot;
        Ticket slot;
        int epoch;
        int autoPolicy=-1;
        boolean durableDecisionCommitted,recovered;
        long storageVersion = -1;
        String sourceId = "";
        long receivedNanos, sentNanos;
        String[] archiveCapture;
        String archiveAnchor;
        Object senderMembership;
        String archiveWire;
        Bundle sampleReplay;
        boolean samplePrepared;
        LuaAutoModReport.Notice autoModNotice;
        boolean ambiguousAutoModNotice;

        Pending(String id,String server,String channel,String nick,String event,boolean isEvent,long generation){
            this(id,server,channel,nick,event,isEvent,generation,"","",0L,null);
        }

        Pending(String id, String server, String channel, String nick,
                String event, boolean isEvent, long generation, String commandText,
                String eventText, long eventTimestamp, LuaIdentityQuery identityQuery) {
            this.scriptId = id;
            this.server = server;
            this.channel = channel;
            this.nick = nick;
            this.event = event;
            this.commandText = commandText;
            this.eventText = eventText;
            this.eventTimestamp = eventTimestamp;
            this.identityQuery = identityQuery;
            this.isEvent = isEvent;
            this.generation = generation;
        }
    }

    private static final class AutoEffect {
        final Pending request;
        final String hash,kind,target,value;
        final int policy;
        AutoEffect(Pending original,String hash,String kind,String target,String value,int policy) {
            // No retained payload, projection or ticket.
            request=new Pending(original.scriptId,original.server,original.channel,original.nick,
                    original.event,true,original.generation);
            request.archiveCapture=original.archiveCapture;
            request.archiveWire=original.archiveWire;
            request.senderMembership=original.senderMembership;
            request.autoModNotice=original.autoModNotice;
            request.ambiguousAutoModNotice=original.ambiguousAutoModNotice;
            this.hash=hash;this.kind=kind;this.target=target;this.value=value;this.policy=policy;
        }
        boolean direct(){return "pm".equals(kind)||"notice".equals(kind);}
    }

    private static final class RestartBatch {
        final long generation;
        int remaining;
        int failures;

        RestartBatch(long generation, int remaining) {
            this.generation = generation;
            this.remaining = remaining;
        }
    }

    private ServiceConnection newBinding() {
        return new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                if (binding != this || !running || !bound) return;
                main.removeCallbacks(bindTimeout);
                if (!store.anyEnabled()) {
                    reconcileBinding();
                    return;
                }
                publishReplacement(new Messenger(service));
            }

            @Override public void onServiceDisconnected(ComponentName name) {
                if (binding == this) onSandboxLost();
            }

            @Override public void onBindingDied(ComponentName name) {
                if (binding == this) onSandboxLost();
            }

            @Override public void onNullBinding(ComponentName name) {
                if (binding == this) onSandboxLost();
            }
        };
    }

    private LuaScriptDispatcher(Context context) {
        this.context = context;
        this.store = LuaScriptStore.get(context);
        this.journal = new LuaScriptJournal(context);
        this.inbox = new LuaAutoModInbox(context);
        ioThread.start();
        io = new Handler(ioThread.getLooper());
        ingressThread.start();writer=new Handler(ingressThread.getLooper());
        ingress=new LuaIngressQueue(4096,8*MAX_ACTIONS+32,
                (task,delay)->writer.postDelayed(task,delay),this::inboxError,this::persistBatch,INGRESS_COALESCE_MS);
    }

    public void start() {
        main.post(() -> {
            running = true;
            writer.post(()->{ingress.resumeRetries();initializeInbox();});
            io.post(()->{if(flushInboxDeletions())requestPump();});
            reconcileBinding();
            perfRun++;
            main.removeCallbacks(timerTick);
            main.postDelayed(timerTick, TICK_INTERVAL_MS);
        });
    }

    public void stop() {
        running=false;
        Runnable stop=()->{
            invalidateInboxPolicy();
            main.removeCallbacks(timerTick);
            reconcileBinding();
            io.removeCallbacksAndMessages(null);
            io.post(()->{deletionRetryScheduled=false;flushInboxDeletions();autoModSampleFlushScheduled=false;flushAutoModSamples.run();finishedSlots.clear();deletionWaiters.clear();clearModerationQueues();sentStorage.clear();pumping.set(false);flushJournals();});
            writer.post(ingress::pauseRetries);
            for(String server:new ArrayList<>(privateTabWatchers.keySet()))unwatchScriptPrivateTabs(server);
        };
        if(Looper.myLooper()==main.getLooper())stop.run();else main.post(stop);
    }

    /** Settings-driven reload. */
    public void reload() {reload(false);}
    private void reloadActive(){reload(true);}
    private void reload(boolean requireRunning) {
        String session=observationSession;
        main.post(() -> {
            if(!session.equals(observationSession)||(requireRunning&&!running))return;
            running = true; // Settings may validate scripts without a connection.
            writer.post(ingress::resumeRetries);
            refreshInboxPolicies();
            crashTracker.reset();
            crashGeneration++;
            // Unchanged automatic decisions survive; invalidate manual reservations.
            io.post(moderationPacer::invalidateReservations);
            abortRestarts();
            reconcileBinding();
            main.removeCallbacks(timerTick);
            main.postDelayed(timerTick, TICK_INTERVAL_MS);
            if (remote != null) {
                // Reject old-generation replies, not the new script.
                clearPending();
                io.post(this::loadAll);
            }
        });
    }

    private void detachBinding() {
        main.removeCallbacks(bindTimeout);
        ServiceConnection previous = binding;
        binding = null; // Ignore callbacks from an old Android binding.
        boolean wasBound = bound;
        bound = false;
        if (wasBound && previous != null) {
            try { context.unbindService(previous); }
            catch (IllegalArgumentException ignored) { }
        }
    }

    private void scheduleRecovery() {
        main.removeCallbacks(retrySandbox);
        if (!running || !store.anyEnabled()) {
            reconcileBinding();
            return;
        }
        main.postDelayed(retrySandbox, recovery.remaining(SystemClock.elapsedRealtime()));
    }

    private void reconcileBinding() {
        boolean needed = running && store.anyEnabled();
        if (!needed) {
            main.removeCallbacks(retrySandbox);
            crashTracker.reset();
            crashGeneration++;
            exitCheck = null;
            sandboxIdentity = null;
            remote = null;
            clearPending();
            detachBinding();
            recovery.reset();
            metrics.endOutage(SystemClock.elapsedRealtime(), false);
            return;
        }
        if (bound || exitCheck != null) return;
        long now = SystemClock.elapsedRealtime();
        if (recovery.remaining(now) > 0) {
            scheduleRecovery();
            return;
        }
        main.removeCallbacks(retrySandbox);
        ServiceConnection attempt = newBinding();
        binding = attempt;
        metrics.inc(BIND_ATTEMPT);
        try {
            // Important isolated binding, no foreground privileges.
            bound = context.bindService(new Intent(context, LuaDiagnosticService.class),
                    attempt, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (RuntimeException error) {
            bound = false;
        }
        if (bound) {
            main.postDelayed(bindTimeout, BIND_TIMEOUT_MS);
        } else {
            binding = null;
            onBindFailed();
        }
    }

    private void onBindTimeout() {
        if (!bound || remote != null) return;
        detachBinding();
        onBindFailed();
    }

    private void onBindFailed() {
        metrics.inc(BIND_FAILURE);
        long now = SystemClock.elapsedRealtime();
        metrics.beginOutage(now);
        recovery.failed(now);
        scheduleRecovery();
    }

    private void publishReplacement(Messenger replacement) {
        long now = SystemClock.elapsedRealtime();
        LuaEngineMetrics.Gap gap = metrics.endOutage(now, true);
        recovery.connected(now);
        sandboxIdentity = null;
        // Reset/load before publishing the replacement.
        synchronized (this) {
            io.post(() -> {
                synchronized (LuaScriptDispatcher.this) {
                    if (remote != replacement) return;
                }
                if(initializeInbox())flushJournals();
                loadAll();
                if (gap != null && remote == replacement) notifySandboxGap(gap);
            });
            remote = replacement;
        }
    }

    private void notifySandboxGap(LuaEngineMetrics.Gap gap) {
        // Best-effort storage-scoped notice.
        String detail = gap.durationMs + " " + gap.ingress + " " + gap.slots;
        for (ServerConnectionInfo conn :
                ServerConnectionManager.getInstance(context).getConnections()) {
            String server = conn.getUUID().toString();
            if (!console.isPaused(server) && !store.enabledOn(server).isEmpty())
                enqueue("journal_status", server, "", "", detail, "sandbox_gap",
                        System.currentTimeMillis() / 1000);
        }
    }

    private void onSandboxLost() {
        boolean wasPublished = remote != null;
        remote = null;
        detachBinding(); // Prevent BIND_AUTO_CREATE from restarting in a tight loop.
        if (!wasPublished) {
            onBindFailed();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        metrics.beginOutage(now);
        metrics.inc(SANDBOX_EXIT);
        recovery.failed(now);
        Pending active = pending.get(crashTracker.activeRequestId());
        ExitCheck check = new ExitCheck(sandboxIdentity, active,
                System.currentTimeMillis(), crashGeneration);
        sandboxIdentity = null;
        metrics.add(OUTAGE_SLOTS, clearPending());
        exitCheck = check;
        io.post(() -> lookupSandboxExit(check, 1));
    }

    private void lookupSandboxExit(ExitCheck check, int attempt) {
        LuaSandboxExit.Result result = LuaSandboxExit.lookup(context,
                check.identity, check.observedAt);
        if (result.retryable && attempt < EXIT_LOOKUP_ATTEMPTS) {
            io.postDelayed(() -> lookupSandboxExit(check, attempt + 1), EXIT_LOOKUP_DELAY_MS);
        } else {
            main.post(() -> finishSandboxExit(check, result));
        }
    }

    private void finishSandboxExit(ExitCheck check, LuaSandboxExit.Result result) {
        if (exitCheck != check) return; // Stopped or superseded.
        exitCheck = null;
        String detail = "Isolated Lua process terminated: " + result.label
                + " (pid " + (check.identity == null ? "unknown" : check.identity.pid)
                + ", observed " + check.observedAt + ")";
        Log.i("TiarcaLua", detail);
        metrics.inc(result.category);
        Pending active = check.active;
        if (active != null && check.generation == crashGeneration) {
            Script script = store.find(active.scriptId);
            if (script != null && script.enabled) {
                // System deaths are not strikes; bound unknown crash retries.
                if (result.penalize && crashTracker.terminated(active.scriptId, active.isEvent)) {
                    store.fail(active.scriptId,
                            "Lua sandbox terminated twice while loading or executing this script: "
                                    + result.label);
                } else {
                    store.recordLog(active.scriptId, detail);
                }
                console.log(active.server, active.scriptId, detail);
            }
        }
        if (!store.anyEnabled()) reconcileBinding();
        else scheduleRecovery();
    }

    private void abortRestarts() {
        for (Map.Entry<String, RestartBatch> entry : restarts.entrySet())
            console.failRestart(entry.getKey(), entry.getValue().generation);
        restarts.clear();
    }

    private int clearPending() {
        crashTracker.clearActive();
        pending.clear();
        subscriptions.clear();
        identityEpoch.incrementAndGet();
        liveQueries.clear();
        int cancelled = dispatchSlots.clearAndCount();
        metrics.add(CANCELLED_SLOTS, cancelled);
        metrics.memoryUnavailable();
        abortRestarts();
        return cancelled;
    }

    private void discardPendingForNetwork(String server) {
        io.post(() -> invalidateInboxNetwork(server));
        for (Map.Entry<Integer, Pending> entry : pending.entrySet()) {
            Pending value = entry.getValue();
            if (server.equals(value.server) && pending.remove(entry.getKey(), value)
                    && value.isEvent) {
                metrics.inc(EFFECTS_SKIPPED);
                finishSlot(value.slot);
            }
        }
    }

    private int registerRequest(Message message,Pending identity) {
        int id = sequence.incrementAndGet();
        message.replyTo = replies;
        message.getData().putInt(EXTRA_REQUEST_ID, id);
        if (message.what == REQUEST_LOAD)
            subscriptions.begin(identity.scriptId, "restart".equals(identity.event)
                    ? identity.server : "", id);
        pending.put(id, identity);
        return id;
    }

    private boolean sendMessage(Message message, Pending identity) {
        Messenger target=remote;
        if(target==null)return false;
        int id=registerRequest(message,identity);
        try {
            target.send(message);
            return true;
        } catch (RemoteException | RuntimeException error) {
            pending.remove(id);
            if (identity.isEvent) sentStorage.remove(identity.scriptId);
            return false;
        }
    }

    /** Coordinator-only, FIFO. */
    private static Message loadRequest(String script, String server, byte[] source) {
        Message request = Message.obtain(null, REQUEST_LOAD);
        Bundle data = new Bundle();
        data.putString(EXTRA_SCRIPT_ID, script);
        if (server != null) data.putString(EXTRA_SERVER, server);
        data.putByteArray(EXTRA_SOURCE, source);
        request.setData(data);
        return request;
    }

    private void loadAll() {
        Messenger target = remote;
        if (target == null) return;
        subscriptions.clear();
        identityEpoch.incrementAndGet();
        liveQueries.clear();
        sentStorage.clear();
        try {
            target.send(Message.obtain(null, REQUEST_RESET));
        } catch (RemoteException error) {
            return;
        }
        for (Script script : store.list()) {
            if (!script.enabled || script.serverIds.isEmpty()) continue;
            byte[] source;
            try {
                source = store.sourceBytes(script);
            } catch (IOException error) {
                store.fail(script.id, "Lua source changed or unavailable");
                continue;
            }
            Message request = loadRequest(script.id, null, source);
            // Global load; first approved network routes errors only.
            String reportingNetwork=script.serverIds.get(0);
            Pending load=new Pending(script.id, reportingNetwork, "", "", "", false,
                    console.generation(reportingNetwork));
            load.epoch=identityEpoch.get();
            sendMessage(request,load);
        }
    }

    private static boolean fits(String value,int chars,int bytes){
        return value!=null&&value.length()<=chars&&value.getBytes(StandardCharsets.UTF_8).length<=bytes;
    }

    public void onMessage(ServerConnectionInfo connection, String channel, MessageInfo info) {
        if (connection == null || info == null || info.getType() == null ||
                channel == null || channel.isEmpty() ||
                info.isStatusMessage() || info.getBatch() != null) return;
        MessageType type = info.getType();
        boolean content = type == MessageType.NORMAL ||
                type == MessageType.NOTICE ||
                type == MessageType.ME;
        String event;
        if (content) event = "message";
        else if (type == MessageType.JOIN) event = "join";
        else if (type == MessageType.PART) event = "part";
        else if (type == MessageType.QUIT) event = "quit";
        else if (type == MessageType.NICK_CHANGE &&
                info instanceof NickChangeMessageInfo) event = "nick";
        else if (type == MessageType.KICK &&
                info instanceof KickMessageInfo) event = "kick";
        else if (type == MessageType.TOPIC) event = "topic";
        else if (type == MessageType.MODE &&
                info instanceof ChannelModeMessageInfo) {
            // One mode observation; legacy ban subscription remains.
            MessageSenderInfo modeSender = info.getSender();
            if (modeSender == null || modeSender.getNick() == null) return;
            long modeTime = info.getDate() == null ? System.currentTimeMillis()/1000 :
                    info.getDate().getTime()/1000;
            String modeServer = connection.getUUID().toString();
            if(!fits(channel,64,96)||!fits(modeSender.getNick(),64,96))return;
            List<Script> modeRecipients=eventRecipients(modeServer,"mode",null);
            boolean observeModes = !modeRecipients.isEmpty();
            String[] modeIdentity = observeModes ? captureSender(connection, channel, modeSender) : null;
            for (ChannelModeMessageInfo.Entry entry :
                    ((ChannelModeMessageInfo) info).getEntries()) {
                if (observeModes) {
                    String param = entry.getParam() == null ? "" : entry.getParam();
                    // Never export passwords or sensitive unset values.
                    boolean redacted = entry.getMode() == 'k' || entry.getType() == ChannelModeMessageInfo.EntryType.VALUE_EXACT_UNSET;
                    if (redacted) param = "";
                    if(fits(param,1024,2048))
                        enqueueWithData("mode", modeServer, channel, modeSender.getNick(), param,
                                (entry.isRemoved() ? "-" : "+") + entry.getMode() + ":" +
                                        (redacted ? "redacted" : entry.getType().name()), modeTime,
                                null,null,null,modeIdentity,null,"",null,modeRecipients);
                }
                if (entry.getMode() != 'b' || entry.isRemoved() ||
                        entry.getParam() == null || entry.getParam().isEmpty()) continue;
                String mask = entry.getParam();
                if(!fits(mask,1024,2048))continue;
                enqueue("ban", modeServer, channel,
                        modeSender.getNick(), mask, "", modeTime);

            }
            return;
        }
        else return;

        MessageSenderInfo sender = info.getSender();
        if (sender == null || sender.getNick() == null) return;
        if (content) {
            if (info.getMessage() == null) return;
            // Suppress echo loops, not presence.
            try {
                if (sender.getNick().equalsIgnoreCase(connection.getUserNick())) {
                    if (!(connection.getApiInstance() instanceof ServerConnectionApi) ||
                            !((ServerConnectionApi) connection.getApiInstance()).getServerConnectionData()
                                    .getSupportList().getSupportedChannelTypes().contains(channel.charAt(0))) return;
                    event = "own_message"; // Never deliver own messages to ordinary message handlers.
                }
            } catch (RuntimeException ignored) {
                return;
            }
        }
        String value = "nick".equals(event) ?
                ((NickChangeMessageInfo) info).getNewNick() : info.getMessage();
        if (value == null) value = "";
        if(!fits(channel,64,96)||!fits(sender.getNick(),64,96)||!fits(value,1024,2048))return;
        // KICK type=target, nick=actor.
        String messageType = "kick".equals(event) ?
                ((KickMessageInfo) info).getKickedNick() :
                content ? type.name().toLowerCase(java.util.Locale.ROOT) : "";
        if(!fits(messageType,64,96))return;
        long timestamp = info.getDate() == null ?
                System.currentTimeMillis()/1000 : info.getDate().getTime()/1000;
        String server = connection.getUUID().toString();
        // Capture observed sender without roster/DB reads.
        String[] observed = null;
        Object senderMembership = null;
        List<Script> recipients=running&&!console.isPaused(server)?eventRecipients(server,event,null):null;
        if (recipients!=null) {
            for (Script script : recipients) {
                if (script.allowUserInfo) {
                    observed = captureSender(connection, channel, sender);
                    break;
                }
            }
        }
        // Capture endpoint/mapping at ingress, never reconstruct during replay.
        if ("message".equals(event) && "normal".equals(messageType) &&
                sender.hasLiveIdentityObservation() && observed != null && observed.length == 5) {
            try {
                if (connection.getApiInstance() instanceof ServerConnectionApi) {
                    ServerConnectionData live = ((ServerConnectionApi) connection.getApiInstance())
                            .getServerConnectionData();
                    io.mrarm.chatlib.irc.PassiveIdentityObserver observer=live.getPassiveIdentityObserver();
                    String scope=observer instanceof io.mrarm.irc.identity.IdentityCollector?
                            ((io.mrarm.irc.identity.IdentityCollector)observer).liveScope(
                                    live.getSupportList().getCaseMapping(),sender.getNick(),
                                    observed[0],observed[1],observed[3]):null;
                    observed = LuaArchiveIdentity.capture(context, observed,
                            connection.getIdentityArchiveNetwork(),
                            live.getSupportList().getCaseMapping(),scope);
                    senderMembership = live.getIdentityCache().membershipToken(channel,sender.getNick());
                }
            } catch (RuntimeException unavailable) { /* No authoritative archive capture; fail closed at dispatch. */ }
        }
        enqueueWithData(event, server, channel, sender.getNick(), value, messageType,
                timestamp, null, null, null, observed, null, "", senderMembership,recipients);
    }

    private static String[] captureSender(ServerConnectionInfo connection, String channel,
                                          MessageSenderInfo sender) {
        try {
            if (!(connection.getApiInstance() instanceof ServerConnectionApi)) return null;
            return LuaIdentityQuery.sender(((ServerConnectionApi) connection.getApiInstance())
                    .getServerConnectionData(), channel, sender);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Local /lua only; enabled network scripts. False retains input for retry. */
    public void avatarPerf(ServerConnectionInfo connection){
        io.post(()->{for(String line:SimosnapAvatarLoader.perf(context)){
            DiagnosticLog.i(context,"AVATAR",()->line);
            postConsole(connection,"[Avatar] "+line);
        }});
    }
    public boolean onCommand(ServerConnectionInfo connection, String channel, String command) {
        if (connection == null || command == null || command.isEmpty())
            return false;
        if (!connection.isConnected() || connection.getApiInstance() == null)
            return false;
        String target = channel == null ? "" : channel;
        String nick = connection.getUserNick();
        if (nick == null) nick = "";
        if (!fits(target,64,96)||!fits(nick,64,96)||!fits(command,1024,2048)||
                command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0 ||
                command.indexOf('\0') >= 0)
            return false;
        String builtin = command.trim().toLowerCase(Locale.ROOT);
        String server = connection.getUUID().toString();
        if("avatar perf".equals(builtin)){avatarPerf(connection);return true;}
        if ("stop".equals(builtin)) {
            console.stop(server);
            main.post(() -> {
                discardPendingForNetwork(server);
                restarts.remove(server);
                io.post(() -> clearModerationQueues(server));
                emitConsole(connection, "[Lua] Script sospesi su questa rete. /lua start per riprendere.");
            });
            return true;
        }
        if ("start".equals(builtin)) {
            if (console.start(server) < 0) {
                emitConsole(connection, "[Lua] Riavvio in corso; /lua status per dettagli.");
                return true;
            }
            main.post(() -> {
                discardPendingForNetwork(server);
                restarts.remove(server);
                emitConsole(connection, "[Lua] Script ripresi su questa rete.");
            });
            return true;
        }
        if ("restart".equals(builtin)) {
            long generation = console.beginRestart(server);
            if (generation < 0) {
                emitConsole(connection, "[Lua] Riavvio gia' in corso.");
                return true;
            }
            main.post(() -> restartNetwork(connection, server, generation));
            return true;
        }
        if ("list".equals(builtin) || "help".equals(builtin) ||
                "status".equals(builtin) || "log".equals(builtin) || "perf".equals(builtin)) {
            showBuiltinCommand(connection, builtin);
            return true;
        }
        if (console.isPaused(server)) {
            emitConsole(connection, "[Lua] Script sospesi: /lua start o /lua restart.");
            return true;
        }
        String normalized=command.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");
        if("harvester purge confirm".equals(normalized)||"harvester purge all confirm".equals(normalized)) {
            boolean all="harvester purge all confirm".equals(normalized);
            Script harvester=null;
            for(Script candidate:store.enabledOn(server))if("harvester.lua".equals(candidate.name)
                    &&candidate.allowStorage){harvester=candidate;break;}
            if(harvester==null)emitConsole(connection,"[Lua] Harvester con accesso allo storage non attivo su questa rete.");
            else {
                Intent intent=new Intent(context,HarvesterPurgeActivity.class);
                intent.putExtra(HarvesterPurgeActivity.SCRIPT_ID,harvester.id);
                intent.putExtra(HarvesterPurgeActivity.SERVER_ID,server);
                intent.putExtra(HarvesterPurgeActivity.ALL_NETWORKS,all);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try{context.startActivity(intent);}catch(RuntimeException error){emitConsole(connection,"[Lua] Conferma purge non disponibile.");}
            }
            return true;
        }
        return enqueue("command", server, target, nick,
                command, "", System.currentTimeMillis() / 1000);
    }

    void purgeHarvesterJournals(String scriptId,String server,boolean allNetworks) {
        io.post(()->{
            try {
                Script script=store.find(scriptId);
                if(script==null||!"harvester.lua".equals(script.name)||!script.allowStorage)
                    throw new IOException("Harvester storage consent is unavailable");
                // Drain committed appends first. If a durable outbox could not
                // be written, discard only the selected journal scope so it
                // cannot recreate files after the purge completes.
                flushJournal(scriptId);
                int pending=inbox.removeJournalRows(scriptId,allNetworks?null:server);
                LuaScriptJournal.PurgeResult result=journal.purge(scriptId,server,allNetworks);
                String message=context.getString(allNetworks?R.string.harvester_purge_success_all:
                        R.string.harvester_purge_success_network,result.files,result.bytes,pending);
                try{emitConsole(connection(server),"[Lua] "+message);}catch(RuntimeException ignored){}
            } catch(IOException error) {
                try{emitConsole(connection(server),"[Lua] "+context.getString(R.string.harvester_purge_failed,
                        error.getMessage()));}catch(RuntimeException ignored){}
            }
        });
    }

    long estimateHarvesterPurge(String scriptId,String server,boolean allNetworks) throws IOException {
        return journal.purgeBytes(scriptId,server,allNetworks);
    }

    private void emitConsole(ServerConnectionInfo connection, String text) {
        try {
            if (connection == null || !(connection.getApiInstance() instanceof ServerConnectionApi))
                return;
            ((ServerConnectionApi) connection.getApiInstance())
                    .getServerConnectionData().getServerStatusData()
                    .addMessage(new StatusMessageInfo(null, new Date(),
                            StatusMessageInfo.MessageType.NOTICE, text));
        } catch (RuntimeException ignored) {
            // Diagnostics never affect IRC.
        }
    }

    private void autoTransportFailed(ServerConnectionInfo connection,Script script,
                                     Pending request,String action) {
        metrics.inc(AUTO_TRANSPORT_FAILED);
        String line="[Lua: "+script.name+"] "+request.channel+" - "+request.nick+
                " - "+action+": scrittura IRC fallita";
        store.recordLog(script.id,line);
        main.post(() -> {
            if(!recordAutoModFailure(connection,request,action,"scrittura IRC fallita"))
                emitConsole(connection,line);
        });
    }

    /** Main: same-decision failure only. */
    private boolean recordAutoModFailure(ServerConnectionInfo connection,Pending request,String operation,String reason) {
        try {
            LuaAutoModReport.Notice notice=request.ambiguousAutoModNotice?null:request.autoModNotice;
            if(notice==null||connection==null||!(connection.getApiInstance() instanceof ServerConnectionApi))return false;
            return notice.recordFailure(request.channel,request.nick,operation,reason)&&
                    ((ServerConnectionApi)connection.getApiInstance()).getServerConnectionData()
                            .getServerStatusData().notifyMessageChanged(notice);
        } catch(RuntimeException ignored) {return false;}
    }

    /** Report success only after transport write. */
    private void submitModerationCommand(ServerConnectionInfo connection,IRCConnection api,
                                         Script script,Pending request,String verb,
                                         boolean trailing,String[] args,String channel,String action,
                                         String nick,String detail) {
        boolean automatic=automaticEffect(script,request);
        api.sendCommand(verb,trailing,args,ignored -> {
            if(automatic)metrics.inc(AUTO_TRANSPORT_WRITTEN);
            logModerationSent(connection,script,request,channel,action,nick,detail);
        },ignored -> {
            if(automatic)autoTransportFailed(connection,script,request,action);
            else postConsole(connection,"[Lua: "+script.name+"] "+action+": scrittura IRC fallita");
        });
        moderationPacer.dispatched(request.server,SystemClock.elapsedRealtime());
        if(automatic)metrics.inc(AUTO_TRANSPORT_REQUESTED);
    }

    /** Socket write is not IRC confirmation. */
    private void logModerationSent(ServerConnectionInfo connection,
                                   Script script, Pending request, String channel,
                                   String action, String nick, String detail) {
        if (script == null) return;
        String text = "[Lua: " + script.name + "] " + channel + " - " + action +
                " " + nick + (detail.isEmpty() ? "" : " (" + detail + ")") +
                " - scritto sul trasporto IRC (non confermato)";
        main.post(() -> {
            LuaAutoModReport.Notice notice = request.ambiguousAutoModNotice ? null : request.autoModNotice;
            if (notice != null && connection.getApiInstance() instanceof ServerConnectionApi) {
                io.mrarm.chatlib.irc.ServerStatusData status =
                        ((ServerConnectionApi) connection.getApiInstance()).getServerConnectionData()
                                .getServerStatusData();
                if (notice.recordSent(channel, nick, action, detail) && status.notifyMessageChanged(notice))
                    return;
            }
            emitConsole(connection, text);
        });
    }

    private void postConsole(ServerConnectionInfo conn,String... lines){
        main.post(()->{for(String line:lines)emitConsole(conn,line);});
    }
    public void perf(ServerConnectionInfo conn){
        int run=++perfRun;
        emitConsole(conn,"[Perf] CPU 100%=1 core; campioni 5/60 s");
        io.post(()->samplePerf(conn,run,null,null,null,null,null,null,null));
    }
    private void samplePerf(ServerConnectionInfo conn,int run,Cpu base,long[] old,long[] oldWork,long[] oldIdentity,long[] oldHeads,long[] oldArchive,long[] oldHistory){
        if(run!=perfRun)return;
        if(base==null){IdentityArchive.startPerformanceWindow();metrics.startPhaseWindow();}
        Cpu host=new Cpu();
        long[] work=metrics.snapshotCounts();
        long[] identity=IdentityCollector.performanceCounters(context);
        long[] heads=inbox.headCounters();
        long[] archive=IdentityArchive.performanceStats(context);
        long[] history=SQLiteMessageStorageApi.performanceCounters();
        long p=base==null?Debug.getPss():-1;
        Messenger target=remote;
        boolean[] done={false};
        java.util.function.Consumer<long[]> finish=c->{
            if(done[0]||run!=perfRun)return;
            done[0]=true;
            final long[] child=remote==target?c:null;
            String report=host.report(base,child,old);
            if(base!=null)report+="\n"+LuaEngineMetrics.workloadDelta(oldWork,work)
                    +"\n"+IdentityCollector.performanceDelta(oldIdentity,identity)
                    +"\nFIFO SQL: interrogazioni "+(heads[0]-oldHeads[0])+"; cache vuote "+(heads[1]-oldHeads[1])+"; righe cache "+(heads[2]-oldHeads[2])
                    +"\nCronologie: righe "+(history[1]-oldHistory[1])+"; commit "+(history[0]-oldHistory[0])
                    +"; batch "+(history[2]-oldHistory[2])+"; rollback "+(history[3]-oldHistory[3])
                    +"; barriere task "+(history[4]-oldHistory[4])+"/"+(history[5]-oldHistory[5])
                    +"; attese "+(history[6]-oldHistory[6])
                    +"\nIdentity CPU operazioni campionate ms "+((archive[0]-oldArchive[0])/1_000_000L)
                    +"; chiamate "+(archive[1]-oldArchive[1])+"; cache grafo hit/miss "
                    +(archive[7]-oldArchive[7])+"/"+(archive[8]-oldArchive[8]);
            report+="\nIdentity cache stima snapshot KiB "+archive[2]/1024+"; snapshot "+archive[3]
                    +"; atomi "+archive[4]+"; maschere "+archive[9]+"; nodi cache "+archive[5]+"; scope "+archive[6];
            if(base==null){
                long q=child==null||child[0]!=0&&child[3]<=0?-1:child[3];
                report+="\nPSS KiB principale "+(p<=0?"n/d":p)+"; Lua "+(q<0?"n/d":q)+"; totale "+(p<=0||q<0?"n/d":p+q);
                io.postDelayed(()->samplePerf(conn,run,host,child,work,identity,heads,archive,history),5000);
                io.postDelayed(()->samplePerf(conn,run,host,child,work,identity,heads,archive,history),60000);
            }
            String text="[Perf] "+report;
            main.post(()->{if(run==perfRun)emitConsole(conn,text);});
        };
        if(target==null){finish.accept(new long[]{0,host.at,0,0});return;}
        Message req=Message.obtain(null,REQUEST_CPU);
        req.arg1=base==null?1:0;
        req.replyTo=new Messenger(new Handler(io.getLooper(),reply->{
            long[] c=reply.getData().getLongArray("cpu");
            finish.accept(c!=null&&c.length==4?c:null);return true;
        }));
        io.postDelayed(()->finish.accept(null),4000);
        try{target.send(req);}catch(RemoteException ignored){finish.accept(null);}
    }

    private void showBuiltinCommand(ServerConnectionInfo connection, String builtin) {
        String server = connection.getUUID().toString();
        List<String> lines = new ArrayList<>();
        if ("help".equals(builtin)) {
            for(String help:new String[]{"help - guida generale","list - script attivi sulla rete",
                    "status - motore, script, errori e coda","perf - contatori e latenze del motore globale",
                    "stop | start - sospende o riprende sulla rete","restart - reinizializza gli script di questa rete",
                    "log - ultimi messaggi degli script sulla rete","mask help | mod help - guida degli script",
                    "avatar perf - cache e download avatar"})lines.add("/lua "+help);
        } else if ("list".equals(builtin)) {
            List<Script> scripts = store.enabledOn(server);
            lines.add(connection.getName() + " - script abilitati: " +
                    scripts.size() + (console.isRestarting(server) ?
                            " (riavvio in corso)" :
                            console.isPaused(server) ? " (sospesi)" : ""));
            for (Script script : scripts)
                lines.add(script.name);
        } else if ("log".equals(builtin)) {
            List<LuaConsoleState.LogLine> history = console.logs(server);
            lines.add(connection.getName() + " - ultimi log: " + history.size());
            if (history.isEmpty()) lines.add("Nessun log disponibile");
            for (LuaConsoleState.LogLine line : history)
                lines.add(line.script + ": " + line.message);
        } else if ("perf".equals(builtin)) {
            perf(connection);
            for (String line : metrics.lines()) lines.add(line);
            lines.add(metrics.outageLine(SystemClock.elapsedRealtime()));
            lines.add("Ingressi: "+ingress.pending()+"; picco "+ingress.peak()
                    +"; callback attivi "+dispatchSlots.size()+"/"+dispatchSlots.peak());
            lines.add("AutoMod azioni in attesa: "+autoEffects.size()+"; picco "+autoEffects.peak()
                    +metrics.counters("; accodate %d; consegnate al trasporto %d; rifiutate %d; invalidate %d; attese anti-flood %d",AUTO_EFFECT_QUEUED,AUTO_EFFECT_HANDLED,AUTO_EFFECT_REJECTED,AUTO_EFFECT_INVALIDATED,AUTO_EFFECT_WAIT));
            lines.add(metrics.counters("AutoMod trasporto (richieste, non conferme IRC): %d; scritture riuscite %d; fallite %d",AUTO_TRANSPORT_REQUESTED,AUTO_TRANSPORT_WRITTEN,AUTO_TRANSPORT_FAILED));
            lines.add(metrics.counters("FIFO SQLite: salvati %d; completati %d; recuperati %d; invalidati %d; residui da processi precedenti %d; errori %d",INBOX_WRITTEN,INBOX_COMMITTED,INBOX_REPLAYED,INBOX_DISCARDED,INBOX_ABANDONED,INBOX_FAILURE));
            io.post(() -> {
                try {
                    long identities=IdentityArchive.diskBytes(context);
                    long moderation=store.storageDiskBytes();
                    long queue=inbox.diskBytes();
                    Runtime runtime=Runtime.getRuntime();
                    long heap=runtime.totalMemory()-runtime.freeMemory();
                    String disk="[Lua] SQLite su disco (byte, inclusi WAL/SHM/journal): identita "
                            +identities+"; storage Lua "+moderation+"; inbox "+queue
                            +"; totale "+(identities+moderation+queue);
                    String memory="[Lua] Heap Java principale: "+heap+" byte";
                    String spool="[Lua] Inbox: "+inbox.count()+" righe; recovery "+inbox.recovering();
                    postConsole(connection,disk,memory,spool);
                } catch(RuntimeException failure) {
                    postConsole(connection,"[Lua] Misure SQLite/RAM non disponibili");
                }
            });
        } else if ("status".equals(builtin)) {
            io.post(() -> {
                int queued = moderationPacer.pendingCount(server);
                int automatic = autoEffects.pendingCount(server);
                main.post(() -> {
                    showNetworkStatus(connection, queued);
                    emitConsole(connection,"[Lua] AutoMod azioni in attesa: "+automatic
                            +" (include eventuale slot pacer attivo)");
                });
            });
            return;
        }
        for (String line : lines) emitConsole(connection, "[Lua] "+line);
    }

    private void showNetworkStatus(ServerConnectionInfo connection, int queued) {
        String server = connection.getUUID().toString();
        List<Script> installed = store.list();
        List<Script> active = store.enabledOn(server);
        boolean paused = console.isPaused(server);
        emitConsole(connection, "[Lua] Stato - " + connection.getName() + ": " +
                (console.isRestarting(server) ? "RIAVVIO IN CORSO" :
                        paused ? "SOSPESO" :
                        remote == null ? "MOTORE NON DISPONIBILE" : "ATTIVO"));
        emitConsole(connection, "[Lua] Script sulla rete: " + active.size() +
                "; moderazioni in coda: " + queued);
        for (Script script : installed) {
            String status = script.isEnabledOn(server) ?
                    (paused ? "sospeso" : remote == null ? "motore assente" : "attivo") :
                    script.enabled ? "abilitato su altre reti" : "disattivato";
            if (script.error != null && !script.error.isEmpty())
                status += " - errore: " + script.error;
            emitConsole(connection, "[Lua] " + script.name + ": " + status);
        }
        emitConsole(connection, "[Lua] Limite memoria VM 2 MiB, globale 32 MiB; campioni in /lua perf");
    }

    private void restartNetwork(ServerConnectionInfo connection, String server,
                                long generation) {
        if (!console.isPaused(server) || console.generation(server) != generation) return;
        discardPendingForNetwork(server);
        io.post(() -> clearModerationQueues(server));
        List<Script> scripts = store.enabledOn(server);
        if (scripts.isEmpty()) {
            console.completeRestart(server, generation);
            emitConsole(connection, "[Lua] Nessuno script abilitato da riavviare.");
            return;
        }
        if (remote == null) {
            console.failRestart(server, generation);
            emitConsole(connection, "[Lua] Motore non disponibile; riavvio non eseguito.");
            return; // Remain paused until explicit /lua start or retry.
        }
        restarts.put(server, new RestartBatch(generation, scripts.size()));
        io.post(() -> {
            for (Script script : scripts) {
                if (!console.isPaused(server) || console.generation(server) != generation)
                    return;
                try {
                    Message load = loadRequest(script.id, server, store.sourceBytes(script));
                    if (!sendMessage(load, new Pending(script.id, server, "", "",
                            "restart", false, generation)))
                        main.post(() -> restartResult(connection, server, generation,
                                script.name, "ERROR: motor IPC unavailable"));
                } catch (IOException error) {
                    main.post(() -> restartResult(connection, server, generation,
                            script.name, "ERROR: script source unavailable"));
                }
            }
        });
    }

    private void restartResult(ServerConnectionInfo connection, String server,
                               long generation, String script, String status) {
        RestartBatch batch = restarts.get(server);
        if (batch == null || batch.generation != generation) return;
        if (!"OK".equals(status)) {
            batch.failures++;
            console.log(server, script, status);
        }
        if (--batch.remaining > 0) return;
        restarts.remove(server);
        if (batch.failures == 0 && console.completeRestart(server, generation)) {
            emitConsole(connection, "[Lua] Riavviati " +
                    (store.enabledOn(server).size()) + " script sulla rete " +
                    connection.getName() + ". Memoria temporanea azzerata.");
        } else if (batch.failures > 0) {
            console.failRestart(server, generation);
            emitConsole(connection, "[Lua] Riavvio incompleto (" + batch.failures +
                    " errori). Script sospesi: /lua log per i dettagli.");
        }
    }

    /** Consented identity events in shared channels only. */
    public void onIdentityObservation(ServerConnectionInfo connection, ServerConnectionData data,
            String event, String nick, Identity identity) {
        if (!("account".equals(event) || "chghost".equals(event)) ||
                !LuaIdentityQuery.valid(nick, 95) || nick.length() > 64) return;
        String server = connection.getUUID().toString();
        if(console.isPaused(server))return;
        List<Script> recipients=eventRecipients(server,event,null);
        if(recipients.isEmpty())return;
        String account = identity.account != null ? identity.account : identity.accountKnown ? "*" : "";
        String[] sender = { identity.ident == null ? "" : identity.ident,
                identity.host == null ? "" : identity.host, "", account,
                identity.realname == null ? "" : "1" + identity.realname };
        int[] caps = {95, 255, 31, 95, 257};
        for (int i = 0; i < caps.length; i++)
            if (!LuaIdentityQuery.valid(sender[i], caps[i])) sender[i] = "";
        long now = System.currentTimeMillis() / 1000;
        for (String channel : data.getJoinedChannelList()) {
            if (channel.length() > 64 || !LuaIdentityQuery.valid(channel, 96) ||
                    !data.getIdentityCache().hasSharedMember(channel, nick)) continue;
            enqueueWithData(event, server, channel, nick, "", "", now,
                    null,null,null,sender,null,"",null,recipients);
        }
    }

    public void onConnectionChanged(ServerConnectionInfo connection, boolean connected) {
        if (connection == null) return;
        if (!connected) {
            String serverId = connection.getUUID().toString();
            console.disconnected(serverId);
            io.post(() -> clearModerationQueues(serverId));
        }
        enqueue(connected ? "connected" : "disconnected",
                connection.getUUID().toString(), "", "", "", "",
                System.currentTimeMillis() / 1000);
        if (connected) main.post(this::reconcileBinding);
    }

    private boolean enqueue(String event, String server, String channel,
                            String nick, String text, String messageType, long time) {
        return enqueueWithData(event,server,channel,nick,text,messageType,time,null,null,null,null,null,"",null,null);
    }

    /** Targeted async history reply. */
    private boolean enqueueOnly(String event, String server, String channel,
                                String nick, String text, String messageType, long time,
                                String onlyScriptId) {
        return enqueueWithData(event,server,channel,nick,text,messageType,time,onlyScriptId,null,null,null,null,"",null,null);
    }

    private List<Script> eventRecipients(String server, String event,
                                                        String onlyScriptId) {
        List<Script> result = new ArrayList<>();
        int eventIndex=LuaEventSubscriptions.eventIndex(event);
        for (Script script : store.ingressPolicies()) {
            if (!script.isEnabledOn(server)) continue;
            if (onlyScriptId != null && !onlyScriptId.equals(script.id)) continue;
            if (("account".equals(event) || "chghost".equals(event)) && !script.allowUserInfo) continue;
            if ("journal_status".equals(event) && !script.allowStorage) continue;
            if (subscriptions.accepts(script.id, server, eventIndex)) result.add(script);
        }
        return result;
    }

    private static boolean queuedAutoMod(Script script) {
        return v4Script(script) && script.allowStorage;
    }

    // Recover observations, not old IRC effects.
    static boolean passiveInbox(Script s) {
        return s!=null&&s.enabled&&s.allowStorage&&!v4Script(s);
    }

    static boolean passiveObservation(String event){
        switch(event){
            case "message":case "own_message":case "join":case "part":case "quit":case "nick":
            case "kick":case "ban":case "mode":case "topic":case "account":case "chghost":case "moderation_log":return true;
            default:return false;
        }
    }

    private void inboxError(Throwable failure) {
        metrics.inc(INBOX_FAILURE);
        Log.e("TIARCA-Lua","AutoMod inbox unavailable",failure);
    }

    /** Idle maintenance, never admission. */
    private void maintainAutoModDatabases(){
        if(!running||ingress.pending()!=0||dispatchSlots.size()!=0)return;
        try{
            if(inbox.recovering())pruneInbox();
            if(inbox.count()==0){
                // Recovery spool must have been inspected before orphan receipts are discarded.
                if(observationSession.equals(initializedSession))store.clearReceiptsWhenInboxEmpty();
                store.compactStorageFreedPages();inbox.compactFreedPages();
            }
        }catch(RuntimeException failure){inboxError(failure);}
    }

    private synchronized boolean initializeInbox(){
        return observationSession.equals(initializedSession)||pruneInbox();
    }

    private synchronized boolean pruneInbox(){
        String session=observationSession;
        try{
            metrics.add(INBOX_ABANDONED,inbox.beginSession(session,store.list()));
            initializedSession=session;
            return true;
        }catch(RuntimeException failure){initializedSession=null;inboxError(failure);return false;}
    }

    private int currentInboxPolicy(String id) {
        synchronized(store) {
            synchronized(inboxPolicies) {
                return inboxPolicies.current(id,store.find(id));
            }
        }
    }

    private int captureInboxPolicy(Script snapshot) {
        synchronized(inboxPolicies) {
            Script current=store.ingressPolicy(snapshot.id);
            int epoch=inboxPolicies.current(snapshot.id,current);
            return LuaScriptPolicyEpochs.same(snapshot,current)?epoch:-1;
        }
    }

    private void refreshInboxPolicies(){
        for(String id:inboxPolicies.ids())currentInboxPolicy(id);
        writer.post(this::pruneInbox);
    }

    private void invalidateInboxPolicy(){
        // Stop revokes live privileges, retains observations.
        observationSession=UUID.randomUUID().toString();
        inboxPolicies.clear();
        writer.post(this::initializeInbox);
    }

    private void invalidateInboxNetwork(String server) {
        if(!initializeInbox())return;
        long generation=console.generation(server);
        try {
            int removed=inbox.invalidateNetwork(server,generation);
            metrics.add(INBOX_DISCARDED,removed);
        } catch(RuntimeException failure) {inboxError(failure);}
    }

    // Writer-only staging; the consumer cannot observe a partial SQLite transaction.
    private final List<ContentValues> staged=new ArrayList<>();
    private final List<String> rejectedQueries=new ArrayList<>();
    private int stagedFiltered,stagedDiscarded;
    private int persistBatch(List<BooleanSupplier> work){
        long phase=metrics.beginPhase();
        try{
        if(work.isEmpty()||!initializeInbox())return 0;
        staged.clear();rejectedQueries.clear();stagedFiltered=stagedDiscarded=0;
        try{
            for(BooleanSupplier item:work)if(!item.getAsBoolean())return 0;
            if(!staged.isEmpty()){
                long[] ids=inbox.insertBatch(staged);
                metrics.inc(INBOX_BATCH);
                for(long id:ids)if(id>0)metrics.inc(INBOX_WRITTEN);
                requestPump();
            }
            metrics.add(SCOPE_FILTERED,stagedFiltered);metrics.add(INBOX_DISCARDED,stagedDiscarded);
            for(String source:rejectedQueries)liveQueries.remove(source);
            return work.size();
        }catch(RuntimeException failure){inboxError(failure);return 0;}
        finally{staged.clear();rejectedQueries.clear();}
        }finally{metrics.endPhase(CPU_INGRESS_NS,phase);}
    }
    private boolean persistInbox(List<Script> recipients,EventInput input,Map<String,Integer> policies) {
        String anchor=null;
        long membershipId=IrcIdentityCache.membershipId(input.membership);
        for(Script snapshot:recipients){
            Script script=store.find(snapshot.id);
            int policy=policies.getOrDefault(snapshot.id,-1);
            boolean passive=passiveInbox(script)&&LuaAutoModStats.scope(input.channel)&&passiveObservation(input.event);
            boolean previous=!input.receipt.startsWith(observationSession+":");
            if((!running||previous||console.generation(input.server)!=input.generation)&&!passive||console.isPaused(input.server)||
                    policy<0||(!previous&&policy!=currentInboxPolicy(snapshot.id))||script==null||!script.isEnabledOn(input.server)||
                    !LuaScriptPolicyEpochs.same(snapshot,script)) {
                stagedDiscarded++;
                rejectedQueries.add(input.receipt);continue;
            }
            try {
                // Older commands may change scope; recheck after the FIFO is empty.
                if(!store.observationAllowed(script,input.server,input.channel,input.event,input.messageType)
                        &&!dispatchSlots.busy(script.id)&&!inbox.hasPending(script.id)
                        &&staged.stream().noneMatch(v->script.id.equals(v.getAsString("script")))
                        &&!store.observationAllowed(script,input.server,input.channel,input.event,input.messageType)){
                    stagedFiltered++;continue;
                }
                boolean mod=queuedAutoMod(script)&&"message".equals(input.event)&&"normal".equals(input.messageType)&&
                        input.sender!=null&&input.sender.length==LuaArchiveIdentity.CAPTURE_FIELDS;
                if(mod&&anchor==null)anchor=archiveIdentity.anchor(context,input.sender,input.nick,input.receivedAt,input.time);
                LuaAutoModInbox.Payload payload=new LuaAutoModInbox.Payload(input.event,input.messageType,input.source,
                        script.allowUserInfo?input.historyIdent:null,script.allowUserInfo?input.historyHost:null,
                        script.allowUserInfo?input.sender:null,input.epoch);
                staged.add(LuaAutoModInbox.values(passive?"":input.receipt.substring(0,input.receipt.lastIndexOf(':')),script.id,script.inboxKey(),input.server,input.channel,input.nick,
                        input.text,input.receipt,input.time,input.generation,policy,payload,
                        mod?anchor:"",mod?membershipId:0,input.receivedNanos));
            } catch(RuntimeException failure) {inboxError(failure);return false;}
        }
        return true;
    }

    private void requestPump(){
        if(running&&remote!=null&&pumping.compareAndSet(false,true)&&!io.postDelayed(this::pumpInbox,PUMP_COALESCE_MS))pumping.set(false);
    }

    private void pumpInbox(){
        pumping.set(false);
        if(remote==null||!running)return;
        boolean retry=!initializeInbox();
        if(!retry){
            List<Script> ready=new ArrayList<>();
            List<String> ids=new ArrayList<>();
            for(Script script:store.list()){
                if(!script.enabled||!subscriptions.confirmed(script.id,"")||dispatchSlots.busy(script.id)||inboxDeletions.hasScript(script.id))continue;
                if(ingress.controlAvailable()<(dispatchSlots.size()+1)*MAX_ACTIONS
                        ||queuedAutoMod(script)&&autoEffects.size()>=256){retry=true;continue;}
                ready.add(script);ids.add(script.id);
            }
            List<OutboundEvent> outgoing=new ArrayList<>();
            try{
                Map<String,Row> heads=inbox.firsts(ids);
                if(!ids.isEmpty())metrics.inc(INBOX_HEAD_BATCH);
                for(Script script:ready){
                    Row row=heads.get(script.id);
                    if(row==null)continue;
                    // Recheck capacity after earlier reservations in this same pass.
                    if(!running||remote==null||!subscriptions.confirmed(script.id,"")||dispatchSlots.busy(script.id))continue;
                    if(ingress.controlAvailable()<(dispatchSlots.size()+1)*MAX_ACTIONS
                            ||queuedAutoMod(script)&&autoEffects.size()>=256){retry=true;continue;}
                    Ticket slot=dispatchSlots.reserve(script.id,row.id,row.source);
                    if(slot!=null)dispatchInboxMessage(row,slot,identityEpoch.get(),outgoing);
                }
            }catch(RuntimeException failure){inboxError(failure);retry=true;}
            finally{sendOutbounds(outgoing);}
        }
        if(retry&&pumping.compareAndSet(false,true)&&!io.postDelayed(this::pumpInbox,1000L))pumping.set(false);
    }

    /** Consent-checked IPC envelope. */
    private static Bundle eventData(String script,String event,String server,String channel,String nick,
                                    String text,String messageType,long time,String source,
                                    LuaChannelSnapshot channels,LuaUserSnapshot users,boolean canReadUsers) {
        Bundle data=new Bundle();
        data.putString(EXTRA_SCRIPT_ID,script);
        data.putString(EXTRA_EVENT,event);
        data.putString(EXTRA_SERVER,server);
        data.putString(EXTRA_CHANNEL,channel);
        data.putString(EXTRA_NICK,nick);
        data.putString(EXTRA_TEXT,text);
        data.putString(EXTRA_MESSAGE_TYPE,messageType);
        data.putLong(EXTRA_TIME,time);
        data.putString(EXTRA_SOURCE_ID,source);
        data.putStringArrayList(EXTRA_CHANNEL_NAMES,channels.names);
        data.putIntArray(EXTRA_CHANNEL_COUNTS,channels.counts);
        data.putBoolean(EXTRA_CHANNELS_TRUNCATED,channels.truncated);
        data.putStringArrayList(EXTRA_USER_FIELDS,users.fields);
        data.putStringArrayList(EXTRA_ROSTER_REALNAMES,users.realnames);
        data.putBoolean(EXTRA_USERS_TRUNCATED,users.truncated);
        data.putBoolean(EXTRA_CAN_READ_USERS,canReadUsers);
        return data;
    }

    private void dispatchInboxMessage(Row row,Ticket slot,int epoch,List<OutboundEvent> outgoing){
        long phase=metrics.beginPhase();
        try{
        if(!running||!dispatchSlots.valid(slot)||remote==null||epoch!=identityEpoch.get())return;
        try{
            Script script=store.find(row.script);
            int policy=currentInboxPolicy(row.script);
            long generation=console.generation(row.server);
            boolean previous=!row.source.startsWith(observationSession+":");
            boolean recovered=previous||row.generation!=generation;
            if(script==null||!script.isEnabledOn(row.server)||!script.inboxKey().equals(row.hash)){
                finishSlot(slot);return;
            }
            if(store.autoModInboxAcked(row.script,row.source)){
                slot.committed=true;
                deliverJournal(row.script,row.server,row.hash,row.plan);
                finishSlot(slot);return;
            }
            if(recovered&&(!row.session.isEmpty()||!passiveInbox(script))){finishSlot(slot);return;}
            LuaAutoModInbox.Payload p=row.payload();
            if((recovered&&!passiveObservation(p.event))||
                    (!previous&&row.policy!=policy)||
                    (("command".equals(p.event)||"identity".equals(p.event))&&p.epoch!=epoch)||
                    !running||console.isPaused(row.server)||!subscriptions.confirmed(row.script,row.server)||
                    !subscriptions.accepts(row.script,row.server,p.event)){
                finishSlot(slot);return;
            }
            if(!store.observationAllowed(script,row.server,p.channel,p.event,p.type)){
                metrics.inc(SCOPE_FILTERED);
                finishSlot(slot);return;
            }
            LuaIdentityQuery query=liveQueries.remove(row.source);
            if("identity".equals(p.event)&&query==null){finishSlot(slot);return;}
            EventInput input=new EventInput(p.event,row.server,p.channel,p.nick,p.text,p.type,row.at,p.source,
                    p.ident,p.host,script.allowUserInfo?p.sender:null,query,recovered?null:membership(row,p),
                    generation,epoch,recovered||row.receivedNanos==0?System.nanoTime():row.receivedNanos,0,row.anchor);
            input.recovered=recovered;
            slot.server=row.server;slot.generation=generation;slot.recoverable=row.session.isEmpty();
            if(recovered)metrics.inc(INBOX_REPLAYED);
            prepareEvent(input,script,slot,policy,outgoing);
        }catch(SQLiteException failure){
            inboxError(failure);io.postDelayed(()->dispatchInboxMessage(row,slot,epoch,null),1000L);
        }catch(IOException|RuntimeException failure){
            inboxError(failure);
            if(slot.committed)io.postDelayed(()->dispatchInboxMessage(row,slot,epoch,null),1000L);
            else finishSlot(slot);
        }
        }finally{metrics.endPhase(CPU_PREPARE_NS,phase);}
    }

    private Object membership(Row row,LuaAutoModInbox.Payload p){
        if(row.membership==0)return null;
        ServerConnectionData live=liveConnectionData(row.server);
        Object token=live==null?null:live.getIdentityCache().membershipToken(p.channel,p.nick);
        return IrcIdentityCache.membershipId(token)==row.membership?token:null;
    }

    private void preserveInboxOnIpcFailure(Pending request,Messenger destination) {
        if(request.slot.inboxId==0)return;
        request.slot.preserveInbox=true;
        main.post(() -> {
            if(destination!=null&&remote==destination)onSandboxLost();
        });
    }


    private boolean enqueueWithData(String event,String server,String channel,String nick,
            String text,String messageType,long time,String onlyScriptId,String historyIdent,
            String historyHost,String[] sender,LuaIdentityQuery query,String inheritedSourceId,
            Object senderMembership,List<Script> ingressRecipients) {
        final long receivedNanos = System.nanoTime();
        final long receivedAt=System.currentTimeMillis();
        metrics.inc(RECEIVED);
        boolean engineAbsent = remote == null;
        boolean paused = console.isPaused(server);
        if (paused || !running) {
            metrics.unavailable(false);
            return false;
        }
        List<Script> recipients=ingressRecipients==null?eventRecipients(server,event,onlyScriptId):ingressRecipients;
        final String receipt=observationSession+":"+observationSequence.incrementAndGet();
        final String sourceId=!inheritedSourceId.isEmpty()?inheritedSourceId:
                ("message".equals(event)||"own_message".equals(event))?receipt:"";
        long currentGeneration = console.generation(server);
        int currentEpoch = identityEpoch.get();
        EventInput input=new EventInput(event,server,channel,nick,text,messageType,time,sourceId,
                historyIdent,historyHost,sender,query,senderMembership,currentGeneration,currentEpoch,
                receivedNanos,receivedAt,null);
        input.receipt=receipt;
        if(engineAbsent&&query!=null||"command".equals(event)&&
                (engineAbsent||recipients.stream().anyMatch(s->!subscriptions.confirmed(s.id,server)))){
            metrics.unavailable(engineAbsent);return false;
        }
        if(recipients.isEmpty()){metrics.inc(FILTERED);return false;}
        if(query!=null){
            // Live roster snapshots are not replayable.
            synchronized(liveQueries){
                if(liveQueries.size()>=LuaScriptStore.MAX_SCRIPTS*MAX_ACTIONS)return false;
                liveQueries.put(receipt,query);
            }
        }
        Map<String,Integer> policies=new HashMap<>();
        for(Script script:recipients)policies.put(script.id,captureInboxPolicy(script));
        boolean accepted=postIngress(()->persistInbox(recipients,input,policies));
        if(accepted)metrics.inc(ENQUEUED);
        else{
            liveQueries.remove(receipt);metrics.inc(POST_FAILED);
            for(Script s:recipients)console.log(server,s.name,"Lua ingress non ammesso: "+event);
        }
        return accepted;
    }

    private boolean currentInput(EventInput input){
        return running&&remote!=null&&!console.isPaused(input.server)&&
                console.generation(input.server)==input.generation&&identityEpoch.get()==input.epoch;
    }

    private boolean eligible(EventInput input,Script snapshot,Script script){
        return sameEventPolicy(snapshot,script,input.server,input.event,input.query)&&
                subscriptions.accepts(script.id,input.server,input.event)&&
                (input.query==null||subscriptions.confirmed(script.id,input.server));
    }

    static boolean sameEventPolicy(Script snapshot,Script script,
                                   String server,String event,LuaIdentityQuery query){
        return script!=null&&script.isEnabledOn(server)&&LuaScriptPolicyEpochs.same(snapshot,script)&&
                (!("account".equals(event)||"chghost".equals(event))||script.allowUserInfo)&&
                (!"journal_status".equals(event)||script.allowStorage)&&
                (query==null||"c".equals(query.kind)||script.allowUserInfo);
    }

    /** Materialize only active tickets; waiting tickets hold no roster/storage projection. */
    private void prepareEvent(EventInput input,Script snapshot,Ticket slot,int policy,List<OutboundEvent> outgoing){
        Script script=store.find(snapshot.id);
        if(!currentInput(input)||!dispatchSlots.valid(slot)||!eligible(input,snapshot,script)||
                (policy>=0&&policy!=currentInboxPolicy(script.id))){
            metrics.inc(DISPATCH_REJECTED);
            finishSlot(slot);
            return;
        }
        try{
            metrics.inc(PREPARED);
            boolean mentions=script.allowUserInfo&&v4Script(script)&&
                    "message".equals(input.event)&&"normal".equals(input.messageType);
            ServerConnectionData connectionData=(input.query!=null||mentions)&&!"disconnected".equals(input.event)?
                    liveConnectionData(input.server):null;
            LuaChannelSnapshot channels=LuaChannelSnapshot.empty();
            LuaUserSnapshot users=new LuaUserSnapshot();
            String deliveredText=input.text;
            long deliveredTime=input.time;
            ArrayList<String> channelState=null;
            if(input.query!=null){
                metrics.inc(IDENTITY_QUERY);
                LuaIdentityQuery.Result result=input.query.execute(connectionData);
                channels=result.channels;users=result.users;
                deliveredText=result.metadata(input.query.kind);
                channelState=result.channelState;
                deliveredTime=System.currentTimeMillis()/1000L;
            }else if(mentions&&connectionData!=null){
                try{users=LuaIdentityQuery.mentions(connectionData,input.channel,input.nick,input.text);}
                catch(RuntimeException unavailable){users=new LuaUserSnapshot();}
            }
            if(!currentInput(input)||!eligible(input,snapshot,store.find(snapshot.id))){
                metrics.inc(DISPATCH_REJECTED);
                finishSlot(slot);
                return;
            }
            Bundle data=eventData(script.id,input.event,input.server,input.channel,input.nick,deliveredText,
                    input.messageType,deliveredTime,input.source,channels,users,script.allowUserInfo);
            if(input.sender!=null&&script.allowUserInfo)
                data.putStringArray(EXTRA_SENDER,input.sender.length==LuaArchiveIdentity.CAPTURE_FIELDS?
                        Arrays.copyOf(input.sender,5):input.sender);
            if("history".equals(input.event)&&script.allowUserInfo){
                data.putString(EXTRA_HISTORY_IDENT,input.historyIdent==null?"":input.historyIdent);
                data.putString(EXTRA_HISTORY_HOST,input.historyHost==null?"":input.historyHost);
            }
            if(channelState!=null&&script.allowUserInfo)
                data.putStringArrayList(EXTRA_CHANNEL_STATE,channelState);
            Message message=Message.obtain(null,REQUEST_EVENT);
            message.setData(data);
            Pending request=input.pending(script,slot,policy,deliveredText,deliveredTime);
            if(mentions&&input.sender!=null&&input.sender.length==LuaArchiveIdentity.CAPTURE_FIELDS)
                request.archiveCapture=input.sender;
            dispatchPrepared(message,request,outgoing);
        }catch(RuntimeException failure){
            metrics.inc(DISPATCH_REJECTED);
            Log.e("TIARCA-Lua","Event preparation failed",failure);
            finishSlot(slot);
        }
    }

    private ServerConnectionInfo connection(String server) {
        return ServerConnectionManager.getInstance(context).getConnection(UUID.fromString(server));
    }

    private ServerConnectionData liveConnectionData(String server) {
        try {
            ServerConnectionInfo conn=connection(server);
            if(conn!=null&&conn.isConnected()&&conn.getApiInstance() instanceof ServerConnectionApi)
                return ((ServerConnectionApi)conn.getApiInstance()).getServerConnectionData();
        } catch(RuntimeException ignored) { }
        return null;
    }

    private boolean currentEvent(Pending request) {
        if(!running||!dispatchSlots.valid(request.slot)||request.epoch!=identityEpoch.get()||
                console.isPaused(request.server)||console.generation(request.server)!=request.generation)return false;
        synchronized(store){
            Script current=store.find(request.scriptId);
            return sameEventPolicy(request.scriptSnapshot,current,request.server,request.event,request.identityQuery)&&
                    (request.autoPolicy<0||request.autoPolicy==inboxPolicies.current(request.scriptId,current));
        }
    }

    // Keep each script's slot until its individual receipt is durably removed.
    // Independent scripts may share the same SQLite deletion transaction.
    private final java.util.Set<Ticket> finishedSlots=new java.util.LinkedHashSet<>();
    private void finishSlot(Ticket slot){
        if(slot==null)return;
        if(Looper.myLooper()!=io.getLooper()){io.post(()->finishSlot(slot));return;}
        if(!dispatchSlots.valid(slot)||slot.preserveInbox||remote==null)return;
        if(finishedSlots.add(slot)&&finishedSlots.size()==1)
            io.postDelayed(this::flushFinishedSlots,RECEIPT_COALESCE_MS);
    }

    private void flushFinishedSlots(){
        List<Ticket> batch=new ArrayList<>(finishedSlots);
        finishedSlots.clear();
        List<Ticket> committed=new ArrayList<>(),discarded=new ArrayList<>();
        boolean freed=false;
        for(Ticket slot:batch){
            if(!dispatchSlots.valid(slot)||slot.preserveInbox||remote==null)continue;
            liveQueries.remove(slot.inboxSource);
            boolean retry=slot.recoverable&&!slot.committed&&!console.isPaused(slot.server)&&
                    slot.generation!=console.generation(slot.server);
            if(retry){dispatchSlots.finish(slot);freed=true;}
            else if(slot.removed)freed|=continueOrFinish(slot);
            else (slot.committed?committed:discarded).add(slot);
        }
        freed|=removeFinished(committed,true);
        freed|=removeFinished(discarded,false);
        if(freed)requestPump();
    }

    // Deletions outlive the ticket which admitted them. Only the optional continuation
    // remains tied to a ticket; a reset cannot discard a pending database retry.
    private final LuaInboxDeletions inboxDeletions=new LuaInboxDeletions();
    private final Map<Long,Ticket> deletionContinuations=new HashMap<>();
    // One callback per script can wait while an earlier row is being removed.
    private final LuaInboxDeletions.Waiters deletionWaiters=new LuaInboxDeletions.Waiters();
    private boolean deletionRetryScheduled;
    private final Runnable retryInboxDeletions=()->{
        if(flushInboxDeletions())requestPump();
    };

    private boolean deletionFlushScheduled;
    private final Runnable flushDeferredInboxDeletions=()->{
        deletionFlushScheduled=false;
        if(flushInboxDeletions())requestPump();
    };

    private boolean removeFinished(List<Ticket> slots,boolean committed){
        if(slots.isEmpty())return false;
        boolean flush=false;
        for(Ticket slot:slots)if(dispatchSlots.valid(slot)&&!slot.preserveInbox){
            boolean mayAdvance=committed&&!deletionRetryScheduled&&inboxDeletions.onlyCommitted(slot.script);
            inboxDeletions.add(slot.inboxId,slot.script,slot.inboxSource,committed);
            deletionContinuations.put(slot.inboxId,slot);
            if(!mayAdvance||!advanceBeforeDeletion(slot))flush=true;
        }
        // A failed delete retains its backoff, even if another script completes.
        if(deletionRetryScheduled)return false;
        if(flush)return flushInboxDeletions();
        // Bound waiting if a successor stalls, resets or never replies.
        if(!deletionFlushScheduled){
            deletionFlushScheduled=io.postDelayed(flushDeferredInboxDeletions,DELETION_COALESCE_MS);
            if(!deletionFlushScheduled)return flushInboxDeletions();
        }
        return false;
    }

    /** Acknowledged decisions can hand the slot to the next FIFO row.
     * Passive sample receipts may still be buffered in memory; sanctions are committed
     * durably before effects. A process death can lose buffered passive samples.
     */
    private boolean advanceBeforeDeletion(Ticket slot){
        Ticket next=null;
        try{
            if(!slot.committed||slot.remaining<=1||!running||remote==null||
                    !dispatchSlots.valid(slot)||slot.preserveInbox||
                    !store.autoModInboxAcked(slot.script,slot.inboxSource))return false;
            Script script=store.find(slot.script);
            if(script==null||!script.enabled||!subscriptions.confirmed(script.id,"")||
                    ingress.controlAvailable()<(dispatchSlots.size()+1)*MAX_ACTIONS||
                    queuedAutoMod(script)&&autoEffects.size()>=256)return false;
            Row row=inbox.firstAfter(slot.script,slot.inboxId);
            if(row==null)return false;
            next=dispatchSlots.advanceLogical(slot,row.id,row.source,true);
            if(next!=null){dispatchInboxMessage(row,next,identityEpoch.get(),null);return true;}
        }catch(RuntimeException failure){
            inboxError(failure);
            if(next!=null)dispatchSlots.finish(next);
        }
        return false;
    }

    private boolean flushInboxDeletions(){
        io.removeCallbacks(flushDeferredInboxDeletions);
        deletionFlushScheduled=false;
        io.removeCallbacks(retryInboxDeletions);
        deletionRetryScheduled=false;
        boolean freed=false,failed=false;
        for(boolean committed:new boolean[]{true,false}){
            List<LuaInboxDeletions.Entry> batch=inboxDeletions.snapshot(committed);
            if(batch.isEmpty())continue;
            List<Long> ids=new ArrayList<>(batch.size());
            for(LuaInboxDeletions.Entry entry:batch)ids.add(entry.id);
            try{
                metrics.inc(INBOX_DELETE_CALLS);
                metrics.add(INBOX_DELETE_ROWS,ids.size());
                int removed=inbox.removeIds(ids);
                metrics.inboxDeletionSucceeded(ids.size(),removed);
                metrics.add(committed?INBOX_COMMITTED:INBOX_DISCARDED,removed);
                for(LuaInboxDeletions.Entry entry:batch){
                    freed|=inboxDeletions.finish(entry,()->{
                        if(entry.committed)store.retireInboxReceipt(entry.script,entry.source);
                        Ticket slot=deletionContinuations.get(entry.id);
                        boolean resumed;
                        if(slot!=null&&dispatchSlots.valid(slot)){
                            slot.removed=true;
                            resumed=continueOrFinish(slot);
                        } else {
                            // A reset may have released the ticket while deletion was pending.
                            resumed=true;
                        }
                        deletionContinuations.remove(entry.id);
                        return resumed;
                    });
                    if(!inboxDeletions.hasScript(entry.script)){
                        Runnable waiter=deletionWaiters.remove(entry.script);
                        if(waiter!=null)io.post(waiter);
                    }
                }
                scheduleAutoModSampleFlush();
            }catch(RuntimeException failure){
                inboxError(failure);
                failed=true;
            }
        }
        if(failed&&running&&!deletionRetryScheduled){
            deletionRetryScheduled=io.postDelayed(retryInboxDeletions,inboxDeletions.nextRetryDelayMs());
        } else if(!failed) {
            inboxDeletions.resetRetryDelay();
        }
        return freed;
    }

    /**
     * Continue a bounded run only after this event's receipt is retired.
     * Each successor is freshly checked and projected by dispatchInboxMessage.
     */
    private boolean continueOrFinish(Ticket slot){
        Ticket next=null;
        try{
            if(slot.committed && slot.remaining>1 && running && remote!=null &&
                    dispatchSlots.valid(slot) && !slot.preserveInbox){
                Script script=store.find(slot.script);
                if(script!=null && script.enabled && subscriptions.confirmed(script.id,"") &&
                        ingress.controlAvailable()>=(dispatchSlots.size()+1)*MAX_ACTIONS &&
                        (!queuedAutoMod(script)||autoEffects.size()<256)){
                    Row row=inbox.first(script.id);
                    if(row!=null){
                        next=dispatchSlots.advance(slot,row.id,row.source);
                        if(next!=null){
                            dispatchInboxMessage(row,next,identityEpoch.get(),null);
                            return false;
                        }
                    }
                }
            }
        }catch(RuntimeException failure){
            inboxError(failure);
        }
        dispatchSlots.finish(next==null?slot:next);
        return true;
    }

    /** Per-script serialization across networks. */
    private void dispatchPrepared(Message message,Pending request,List<OutboundEvent> outgoing) {
        Script script=request.scriptSnapshot;
        if(!currentEvent(request)||remote==null||
                !subscriptions.accepts(script.id,request.server,request.event)) {
            metrics.inc(DISPATCH_REJECTED);
            finishSlot(request.slot);
            return;
        }
        Bundle data = message.getData();
        data.putBoolean(EXTRA_CAN_STORE, script.allowStorage);
        try {
            // Resolve after prior commits; no legacy identity fallback.
            String[] preparedSender = data.getStringArray(EXTRA_SENDER);
            if (preparedSender != null && preparedSender.length == 5 && script.allowUserInfo &&
                    v4Script(script) && "message".equals(request.event) &&
                    "normal".equals(data.getString(EXTRA_MESSAGE_TYPE)) &&
                    subscriptions.confirmed(script.id, request.server)) {
                request.archiveWire=archiveIdentity.resolveQueued(context,request.archiveAnchor);
                String[] delivery = Arrays.copyOf(preparedSender, 6);
                delivery[5] = request.archiveWire;
                data.putStringArray(EXTRA_SENDER, delivery);
            }
            Snapshot revision=script.allowStorage?
                    store.storageRevision(script.id,request.server,request.archiveWire,
                            request.eventTimestamp,"timer".equals(request.event),request.channel,
                            "command".equals(request.event)?request.commandText:null,
                            preparedSender!=null&&preparedSender.length>=5&&script.allowUserInfo?preparedSender[3]:null):null;
            // Verified AutoMod continuation reuses exact event, not IRC state.
            if(script.allowStorage&&script.allowUserInfo&&v4Script(script)&&
                    request.archiveWire!=null&&"message".equals(request.event))
                request.sampleReplay=new Bundle(data);
            // Recheck consent after preparation.
            if(!currentEvent(request)||remote==null){
                metrics.inc(DISPATCH_REJECTED);
                sentStorage.remove(script.id);
                finishSlot(request.slot);
                return;
            }
            sendEvent(message,request,revision,false,outgoing);
        } catch (IOException failure) {
            metrics.inc(STORAGE_FAILURE);
            sentStorage.remove(script.id);
            failEvent(request,"Lua persistent data unavailable");
        }
    }

    // One prepared request per script. Batch transport never combines Lua decisions or receipts.
    private static final class OutboundEvent {
        final Message message;final Pending request;final Snapshot payload;
        final boolean replay,fullStorage,deltaStorage;final int rowCount;
        OutboundEvent(Message message,Pending request,Snapshot payload,boolean replay,boolean fullStorage,boolean deltaStorage,int rowCount){
            this.message=message;this.request=request;this.payload=payload;
            this.replay=replay;this.fullStorage=fullStorage;this.deltaStorage=deltaStorage;this.rowCount=rowCount;
        }
    }

    private void sendEvent(Message message,Pending request,Snapshot revision,boolean replay,List<OutboundEvent> outgoing) {
        // Read before Messenger recycles.
        Bundle data=message.getData();
        ArrayList<String> rows=replay?null:data.getStringArrayList(EXTRA_USER_FIELDS);
        int rowCount=rows==null?0:rows.size()/LuaUserSnapshot.FIELDS;
        // Commit exact decision revision, not cached IPC payload version.
        Snapshot previous=sentStorage.get(request.scriptId);
        Snapshot payload=revision==null?null:revision.payload(previous);
        boolean changed=payload!=null&&payload!=previous;
        ArrayList<String> delta=changed?payload.deltaFrom(previous):null;
        data.remove(EXTRA_STORAGE_BASE);
        if(payload==null){
            sentStorage.remove(request.scriptId);
            data.putStringArrayList(EXTRA_STORAGE_PAIRS,new ArrayList<>());
        }else{
            request.storageVersion=revision.version;
            data.putLong(EXTRA_STORAGE_VERSION,payload.version);
            if(delta!=null){
                data.putLong(EXTRA_STORAGE_BASE,previous.version);
                data.putStringArrayList(EXTRA_STORAGE_PAIRS,delta);
            }else if(changed)data.putStringArrayList(EXTRA_STORAGE_PAIRS,payload.pairs());
            else data.remove(EXTRA_STORAGE_PAIRS);
        }
        OutboundEvent event=new OutboundEvent(message,request,payload,replay,changed&&delta==null,delta!=null,rowCount);
        if(outgoing==null)sendOutbounds(java.util.Collections.singletonList(event));
        else outgoing.add(event);
    }

    private void noteSend(OutboundEvent event){
        event.request.sentNanos=System.nanoTime();
        if(!event.replay)metrics.queue(event.request.sentNanos-event.request.receivedNanos);
    }

    private void sendSucceeded(OutboundEvent event){
        metrics.inc(IPC_SENT);
        if(!event.replay)metrics.add(ROSTER_ROWS,event.rowCount);
        if(event.fullStorage)metrics.inc(STORAGE_SNAPSHOT);
        if(event.deltaStorage)metrics.inc(STORAGE_DELTA);
        if(event.payload!=null)sentStorage.put(event.request.scriptId,event.payload);
    }

    private void sendFailed(OutboundEvent event,Messenger destination){
        metrics.inc(IPC_FAILED);
        sentStorage.remove(event.request.scriptId);
        preserveInboxOnIpcFailure(event.request,destination);
        finishSlot(event.request.slot);
    }

    private void sendOutbounds(List<OutboundEvent> outgoing){
        long phase=metrics.beginPhase();
        try{
        if(outgoing.isEmpty())return;
        if(outgoing.size()==1){sendSingle(outgoing.get(0));return;}
        List<OutboundEvent> ready=new ArrayList<>(outgoing.size());
        ArrayList<Bundle> payloads=new ArrayList<>(outgoing.size());
        for(OutboundEvent event:outgoing){
            if(!currentEvent(event.request)){
                metrics.inc(DISPATCH_REJECTED);
                sentStorage.remove(event.request.scriptId);
                finishSlot(event.request.slot);continue;
            }
            ready.add(event);payloads.add(event.message.getData());
        }
        Messenger destination=remote;
        if(destination!=null&&LuaIpcBatch.fits(payloads)){
            int[] ids=new int[ready.size()];
            try{
                for(int i=0;i<ready.size();i++){
                    OutboundEvent event=ready.get(i);
                    noteSend(event);ids[i]=registerRequest(event.message,event.request);
                }
                Message batch=Message.obtain(null,REQUEST_EVENT_BATCH);
                batch.replyTo=replies;
                batch.getData().putParcelableArrayList(EXTRA_BATCH_EVENTS,payloads);
                if(remote!=destination)throw new RemoteException("Sandbox replaced");
                destination.send(batch);
                metrics.inc(IPC_REQUEST_TRANSACTIONS);metrics.inc(IPC_REQUEST_BATCHES);
                for(OutboundEvent event:ready)sendSucceeded(event);
            }catch(RemoteException|RuntimeException failure){
                // Do not resend an uncertain Binder transaction. Existing durable FIFO
                // recovery owns each individual unacknowledged request.
                for(int i=0;i<ready.size();i++){
                    if(ids[i]!=0)pending.remove(ids[i],ready.get(i).request);
                    sendFailed(ready.get(i),destination);
                }
            }
            return;
        }
        for(OutboundEvent event:ready)sendSingle(event);
        }finally{metrics.endPhase(CPU_SEND_NS,phase);}
    }

    private void sendSingle(OutboundEvent event){
        if(!currentEvent(event.request)){
            metrics.inc(DISPATCH_REJECTED);sentStorage.remove(event.request.scriptId);
            finishSlot(event.request.slot);return;
        }
        Messenger destination=remote;
        noteSend(event);
        if(sendMessage(event.message,event.request)){
            metrics.inc(IPC_REQUEST_TRANSACTIONS);sendSucceeded(event);
        }else sendFailed(event,destination);
    }

    private static String safeHistoricIdentity(String value, int limit) {
        return fits(value,limit,limit) &&
                value.indexOf('\n') < 0 && value.indexOf('\r') < 0 &&
                value.indexOf('\t') < 0 && value.indexOf('\0') < 0 ?
                value : "";
    }

    /** Read history only on an authorized explicit callback. */
    private void lookupHistoryForScript(Script script, Pending request,
                                        String channel, String value) {
        if (!script.allowStorage || !script.allowUserInfo ||
                !channel.equals(request.channel) ||
                !("kick".equals(request.event) || "ban".equals(request.event) ||
                  "moderation_log".equals(request.event)) ||
                channel.length() > 64 || value == null) return;
        String[] parts = value.split("\\t", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[0].length() > 64 ||
                !parts[0].matches("[^\\s,!:]+") ||
                !parts[1].matches("[a-z0-9]{1,20}")) return;
        final String nick = parts[0], token = parts[1];
        final String server = request.server;
        final long cutoff = request.eventTimestamp;
        final java.util.function.BiConsumer<String, Long> respond = (body, when) ->
                enqueueOnly("history", server, channel, nick,
                        body == null ? "" : body, token, when, script.id);
        try {
            ServerConnectionInfo conn = connection(server);
            if (conn == null || !(conn.getApiInstance() instanceof ServerConnectionApi)) {
                respond.accept(null, 0L);
                return;
            }
            ServerConnectionApi api = (ServerConnectionApi) conn.getApiInstance();
            // Scoped channel; target may have left.
            MessageFilterOptions filter = new MessageFilterOptions();
            filter.restrictToMessageTypes = Arrays.asList(
                    MessageType.NORMAL, MessageType.ME);
            if(!(api.getMessageStorageApi() instanceof SQLiteMessageStorageApi)) {
                respond.accept(null,0L);return;
            }
            SQLiteMessageStorageApi storage=
                    (SQLiteMessageStorageApi)api.getMessageStorageApi();
            final MessageInfo[] found=new MessageInfo[1];
            storage.scanHistory(channel,filter,true,()->api.getMessageStorageApi()!=storage,
                    (id,m)->{
                        if(m==null||m.getSender()==null||m.getSender().getNick()==null||
                                !nick.equalsIgnoreCase(m.getSender().getNick())||m.getMessage()==null||
                                m.getDate()==null||m.getDate().getTime()/1000>cutoff)return true;
                        found[0]=m;return false;
                    },()->{
                        MessageInfo m=found[0];
                        if(m==null){respond.accept(null,0L);return;}
                        String text=m.getMessage();
                        // Bound IPC text without splitting a surrogate pair.
                        int end=Math.min(512,text.length());
                        if(end<text.length()&&end>0&&Character.isHighSurrogate(text.charAt(end-1)))end--;
                        text=text.substring(0,end);
                        enqueueWithData("history",server,channel,nick,text,token,
                                m.getDate().getTime()/1000,script.id,
                                safeHistoricIdentity(m.getSender().getUser(),96),
                                safeHistoricIdentity(m.getSender().getHost(),256),null,null,"",null,null);
                    },error->respond.accept(null,0L));
        } catch (RuntimeException ignored) {
            respond.accept(null, 0L);
        }
    }

    private boolean handleReply(Message message) {
        Bundle data = message.getData();
        int requestId = data.getInt(EXTRA_REQUEST_ID);
        if (message.what == RESPONSE_SCRIPT_STARTED) {
            Pending started = pending.get(requestId);
            if (remote != null && started != null && started.scriptId.equals(
                    data.getString(EXTRA_SCRIPT_ID))) {
                crashTracker.started(requestId);
                sandboxIdentity = LuaSandboxExit.Identity.fromStarted(data);
            }
            return true;
        }
        if (message.what != RESPONSE_SCRIPT) return true;
        Pending request = pending.remove(requestId);
        if (request == null) return true;
        crashTracker.completed(requestId, request.scriptId, request.isEvent);
        if (request.scriptId.equals(data.getString(EXTRA_SCRIPT_ID)))
            metrics.memory(data.getLong(EXTRA_LUA_BYTES, -1));
        if (request.isEvent) {
            metrics.inc(REPLIED);
            metrics.ipc(System.nanoTime() - request.sentNanos);
            metrics.nativeCall(data.getLong(EXTRA_NATIVE_NANOS, -1));
            // Main: binding/crash; worker: events.
            if(!io.post(()->handleEventReply(request,data)))finishSlot(request.slot);
            return true;
        }
        String id = data.getString(EXTRA_SCRIPT_ID);
        if (!request.scriptId.equals(id)) return true;
        String status = data.getString(EXTRA_STATUS, "");
        if (!request.isEvent && "OK".equals(status)) {
            subscriptions.complete(id, "restart".equals(request.event) ? request.server : "",
                    requestId, data.getInt(EXTRA_EVENT_MASK, -1));
            requestPump();
        }
        if ("restart".equals(request.event)) {
            Script restartScript = store.find(id);
            ServerConnectionInfo conn = null;
            try {
                conn = connection(request.server);
            } catch (RuntimeException ignored) { }
            if (conn != null)
                restartResult(conn, request.server, request.generation,
                        restartScript == null ? id : restartScript.name, status);
            return true;
        }
        Script script = store.find(id);
        if (script != null && script.isEnabledOn(request.server) && !"OK".equals(status)) {
            console.log(request.server, script.name, status);
            store.fail(id, status);
            reloadActive();
        }
        return true;
    }

    /** Fail matching policy, not replacement. */
    private void failEvent(Pending request,String reason){
        synchronized(store){
            if(currentEvent(request)){
                store.fail(request.scriptId,reason);
                reloadActive();
            }
        }
        finishSlot(request.slot);
    }

    /** Worker commits receipt/state before effects; continuation retains its slot. */
    private void handleEventReply(Pending request,Bundle data){
        try{
            completeEvent(request,data);
        }catch(RuntimeException failure){
            metrics.inc(CALLBACK_FAILED);
            Log.e("TIARCA-Lua","Event completion failed",failure);
            failEvent(request,"Lua event completion failed");
        }
    }

    private void completeEvent(Pending request,Bundle data){
        if(inboxDeletions.hasScript(request.scriptId)){
            boolean batchable=LuaInboxDeletions.passiveSampleReply(
                    v4Script(request.scriptSnapshot),request.samplePrepared,
                    request.scriptId,data.getString(EXTRA_SCRIPT_ID),
                    data.getString(EXTRA_STATUS,""),data.getStringArrayList(EXTRA_ACTIONS));
            if(deletionRetryScheduled||!batchable){
                if(!deletionWaiters.offer(request.scriptId,()->currentEvent(request),
                        ()->handleEventReply(request,data))){
                    metrics.inc(EFFECTS_SKIPPED);
                    finishSlot(request.slot);
                } else if(!deletionRetryScheduled&&flushInboxDeletions()) {
                    requestPump();
                }
                return;
            }
        }
        long phase=metrics.beginPhase();
        try{
        if(!currentEvent(request)){
            metrics.inc(EFFECTS_SKIPPED);
            finishSlot(request.slot);
            return;
        }
        Script script=request.scriptSnapshot;
        String id=request.scriptId,status=data.getString(EXTRA_STATUS,"");
        ArrayList<String> actions=data.getStringArrayList(EXTRA_ACTIONS);
        if(!id.equals(data.getString(EXTRA_SCRIPT_ID))||!"OK".equals(status)||
                actions==null||actions.size()>MAX_ACTIONS*3||
                actions.size()%3!=0||actions.contains(null)){
            metrics.inc(CALLBACK_FAILED);
            failEvent(request,"OK".equals(status)?"Lua returned invalid actions":status);
            return;
        }
        if(request.archiveWire!=null&&!LuaArchiveIdentity.currentNative(context,request.archiveWire)){
            metrics.inc(EFFECTS_SKIPPED);
            finishSlot(request.slot);
            return;
        }
        if(v4Script(script)&&actions.size()==3&&
                "store".equals(actions.get(0))&&LuaAutoModSamples.REQUEST.equals(actions.get(1))){
            if(request.sampleReplay==null||request.samplePrepared||!script.allowStorage||
                    !script.allowUserInfo||request.storageVersion<0){
                failEvent(request,"Invalid AutoMod sample request");
                return;
            }
            request.samplePrepared=true;
            replayAutoModSamples(request,actions.get(2));
            return;
        }
        boolean mutates=script.allowStorage,sampleDone=false;
        for(int i=0;i<actions.size();i+=3){
            String kind=actions.get(i);
            if("store".equals(kind)||"erase".equals(kind)){
                mutates=true;
                if("store".equals(kind)&&LuaAutoModSamples.DONE.equals(actions.get(i+1)))sampleDone=true;
            }
        }
        if(request.samplePrepared&&!sampleDone){
            failEvent(request,"Incomplete AutoMod sample callback");
            return;
        }
        if(actions.isEmpty()){
            // No mutation or external effect to replay.
            request.slot.committed=true;
            metrics.inc(NO_ACTION);
            recordCompletion(request);
            finishSlot(request.slot);
            return;
        }
        // A journal-only decision is durable in the inbox itself. Other effects
        // retain the existing commit-before-send path and drain earlier journal plans.
        try{
            if(script.allowStorage&&request.storageVersion>=0&&!v4Script(script)&&
                    !"journal_status".equals(request.event)&&journalOnly(actions)){
                if(queueJournal(request,actions))return;
            }
            if(script.allowStorage&&!v4Script(script)&&!flushJournal(id)){
                io.postDelayed(()->completeEvent(request,data),1000L);return;
            }
        }catch(IOException|RuntimeException failure){
            inboxError(failure);io.postDelayed(()->completeEvent(request,data),1000L);return;
        }
        String journalPlan="";
        if(mutates){
            if(!script.allowStorage||request.storageVersion<0){
                metrics.inc(STORAGE_FAILURE);
                failEvent(request,"Lua storage action without permission");
                return;
            }
            if(request.archiveWire!=null&&!LuaArchiveIdentity.currentNative(context,request.archiveWire)){
                metrics.inc(EFFECTS_SKIPPED);
                finishSlot(request.slot);
                return;
            }
            try{
                List<String> lines=new ArrayList<>();
                for(int i=0;i<actions.size();i+=3)
                    if("journal".equals(actions.get(i))&&actions.get(i+1).isEmpty()&&!"journal_status".equals(request.event))
                        lines.add(actions.get(i+2));
                journalPlan=journal.plan(id,request.server,lines);
            }catch(IOException invalid){
                journal.recordResult(id,request.server,false);
                metrics.inc(JOURNAL_FAILURE);
                console.log(request.server,script.name,"Lua journal: "+invalid.getMessage());
                enqueueOnly("journal_status",request.server,"","","append_failed","error",
                        System.currentTimeMillis()/1000,script.id);
            }
            try{if(!journalPlan.isEmpty())inbox.plan(request.slot.inboxId,journalPlan);}
            catch(RuntimeException failure){
                inboxError(failure);io.postDelayed(()->completeEvent(request,data),1000L);return;
            }
            long begin=System.nanoTime();
            try{
                boolean wrote;
                synchronized(store){
                    if(!currentEvent(request)){
                        metrics.inc(EFFECTS_SKIPPED);
                        finishSlot(request.slot);
                        return;
                    }
                    long[] before=v4Script(script)?store.autoModStorageCounters():null;
                    try {
                        wrote=store.commitStorage(id,request.server,request.storageVersion,actions,
                                request.slot.inboxSource);
                    } finally {
                        if(before==null)metrics.inc(STORAGE_TRANSACTION);
                        else {
                            long[] after=store.autoModStorageCounters();
                            metrics.add(STORAGE_TRANSACTION,after[2]+after[3]-before[2]-before[3]);
                        }
                    }
                    scheduleAutoModSampleFlush();
                    request.slot.committed=true;
                    request.durableDecisionCommitted=queuedAutoMod(script)&&"message".equals(request.event);
                }
                metrics.inc(wrote?STORAGE_WRITE:STORAGE_NOOP);
            }catch(IOException failure){
                metrics.inc(STORAGE_FAILURE);
                if(failure.getCause() instanceof SQLiteException){
                    request.slot.preserveInbox=true;
                    String session=observationSession;
                    io.postDelayed(()->{if(session.equals(observationSession))reloadActive();},1000L);
                }else failEvent(request,"Lua persistent data commit failed: "+failure.getMessage());
                return;
            }finally{metrics.storage(System.nanoTime()-begin);}
        }
        if(!script.allowStorage){
            try{
                synchronized(store){
                    if(!currentEvent(request)){finishSlot(request.slot);return;}
                    store.acknowledgeInbox(id,request.slot.inboxSource);
                    request.slot.committed=true;
                }
            }catch(IOException|RuntimeException failure){
                inboxError(failure);io.postDelayed(()->completeEvent(request,data),1000L);return;
            }
        }
        finishCommitted(request,actions,journalPlan);
        }finally{metrics.endPhase(CPU_REPLY_NS,phase);}
    }

    private final Runnable journalFlush=this::flushJournals;
    private boolean journalScheduled;
    private void scheduleJournalFlush(){
        if(!journalScheduled)journalScheduled=io.postDelayed(journalFlush,JOURNAL_COALESCE_MS);
    }
    private void flushJournals(){
        io.removeCallbacks(journalFlush);journalScheduled=false;
        boolean retry=false;
        for(Script script:store.list())if(script.enabled&&script.allowStorage&&!v4Script(script)&&!flushJournal(script.id))retry=true;
        if(retry&&running)journalScheduled=io.postDelayed(journalFlush,1000L);
    }
    private static boolean journalOnly(List<String> actions){
        for(int i=0;i<actions.size();i+=3)
            if(!"journal".equals(actions.get(i))||!actions.get(i+1).isEmpty())return false;
        return !actions.isEmpty();
    }
    private boolean queueJournal(Pending request,List<String> actions) throws IOException{
        synchronized(store){
            if(!currentEvent(request)){finishSlot(request.slot);return true;}
            String id=request.scriptId,server=request.server;
            List<Row> rows=inbox.journalRows(id);
            if(rows.size()>=32){
                if(!flushJournal(id))throw new IOException("Journal batch unavailable");
                rows=inbox.journalRows(id);
            }
            long offset=journal.size(id,server);
            for(Row row:rows)if(server.equals(row.server))
                offset=Math.max(offset,planEnd(row.plan.substring(2)));
            List<String> lines=new ArrayList<>();
            for(int i=2;i<actions.size();i+=3)lines.add(actions.get(i));
            String plan;
            try{plan=planAt(offset,lines);}
            catch(IOException invalid){return false;} // Ordinary path reports invalid records.
            inbox.plan(request.slot.inboxId,"J:"+plan);
            request.slot.committed=true;request.slot.removed=true; // Ownership passes to the durable journal outbox.
            metrics.inc(JOURNAL_PLANNED);recordCompletion(request);
            finishSlot(request.slot);
            scheduleJournalFlush();
            return true;
        }
    }
    private boolean flushJournal(String id){
        try{
            synchronized(store){
                List<Row> rows;
                while(!(rows=inbox.journalRows(id)).isEmpty()){
                    Script script=store.find(id);
                    Map<String,List<String>> plans=new HashMap<>();
                    for(Row row:rows)
                        if(script!=null&&script.allowStorage&&script.isEnabledOn(row.server)&&script.inboxKey().equals(row.hash))
                            plans.computeIfAbsent(row.server,k->new ArrayList<>()).add(row.plan.substring(2));
                    for(Map.Entry<String,List<String>> entry:plans.entrySet()){
                        int n=journal.applyPlans(id,entry.getKey(),entry.getValue());
                        for(int i=0;i<n;i++)journal.recordResult(id,entry.getKey(),true);
                        metrics.add(JOURNAL_WRITE,n);metrics.inc(JOURNAL_SYNC);
                    }
                    metrics.add(INBOX_COMMITTED,inbox.removeRows(rows));
                }
            }
            return true;
        }catch(IOException|RuntimeException failure){metrics.inc(JOURNAL_FAILURE);inboxError(failure);return false;}
    }

    private void deliverJournal(String id,String server,String key,String plan) throws IOException{
        if(plan.isEmpty())return;
        synchronized(store){
            Script s=store.find(id);
            if(s==null||!s.allowStorage||!s.isEnabledOn(server)||!s.inboxKey().equals(key))return;
            int count=journal.applyPlan(id,server,plan);
            for(int i=0;i<count;i++)journal.recordResult(id,server,true);
            metrics.add(JOURNAL_WRITE,count);metrics.inc(JOURNAL_SYNC);
        }
    }

    private void recordCompletion(Pending request){
        metrics.inc(COMPLETED);
        long elapsed=System.nanoTime()-request.receivedNanos;
        metrics.total(elapsed);
        BenchmarkCompletion observer=BuildConfig.DEBUG?benchmarkCompletion:null;
        if(observer!=null)try {observer.record(request.scriptId,request.channel,request.event,request.eventText,elapsed);}
        catch(RuntimeException ignored) { /* A test observer must never alter event handling. */ }
    }

    private void finishCommitted(Pending request,ArrayList<String> actions,String plan){
        if(!running||!dispatchSlots.valid(request.slot))return;
        try{
            deliverJournal(request.scriptId,request.server,request.scriptSnapshot.inboxKey(),plan);
        }catch(IOException failure){
            metrics.inc(JOURNAL_FAILURE);
            inboxError(failure);io.postDelayed(()->finishCommitted(request,actions,plan),1000L);return;
        }
        // No external effects; state and receipt are already committed.
        if(plan.isEmpty()&&storageOnly(actions)){
            if(currentEvent(request))recordCompletion(request);
            else metrics.inc(EFFECTS_SKIPPED);
            finishSlot(request.slot);
            return;
        }
        // Retire before non-replayable effects.
        try {
            if(inbox.remove(request.slot.inboxId))metrics.inc(INBOX_COMMITTED);
        }catch(RuntimeException failure){
            inboxError(failure);
            io.postDelayed(()->finishCommitted(request,actions,plan),1000L);return;
        }
        request.slot.removed=true;
        store.retireInboxReceipt(request.slot.script,request.slot.inboxSource);
        scheduleAutoModSampleFlush();
        enrichNativeAutoModLogs(request,actions);
        if(!main.post(()->deliverCommittedActions(request,actions)))finishSlot(request.slot);
    }

    static boolean storageOnly(List<String> actions){
        if(actions.isEmpty()||actions.size()%3!=0)return false;
        for(int i=0;i<actions.size();i+=3)
            if(!"store".equals(actions.get(i))&&!"erase".equals(actions.get(i)))return false;
        return true;
    }

    /** Enrich only committed reports. */
    private void enrichNativeAutoModLogs(Pending request,ArrayList<String> actions) {
        if (request.archiveWire==null || !currentEvent(request)) return;
        try {
            for (int i=0;i<actions.size();i+=3) {
                String line=actions.get(i+2);
                if (!"log".equals(actions.get(i)) || !LuaAutoModReport.isNativeDetection(request.event,
                        request.server,request.channel,request.nick,line)) continue;
                java.util.List<String> aliases=LuaArchiveIdentity.diagnosticAliases(context,
                        request.archiveWire,request.nick,LuaAutoModReport.aliasBudget(line));
                actions.set(i+2,LuaAutoModReport.withNativeAliases(line,request.nick,aliases));
            }
        } catch (RuntimeException ignored) {
            // Reporting must not block moderation.
        }
    }

    /** Same coordinator slot; no new ingress. */
    private void replayAutoModSamples(Pending request,String description) {
        String id=request.scriptId;
        Script script=store.find(id);
        if(!currentEvent(request)||remote==null||script==null||
                !script.isEnabledOn(request.server)||!script.allowUserInfo||!script.allowStorage||
                !v4Script(script)||!LuaArchiveIdentity.currentNative(context,request.archiveWire)) {
            metrics.inc(EFFECTS_SKIPPED);
            finishSlot(request.slot);return;
        }
        try {
            boolean passive=description.startsWith("!");
            boolean selective=passive||description.startsWith("?");
            String wire=selective?description.substring(1):description;
            // Validate independently before completing without the Lua decision callback.
            if(passive&&!LuaAutoModSamples.Description.parse(wire,request.eventTimestamp).noDecisionPossible())
                throw new IOException("Invalid passive AutoMod sample");
            Snapshot revision=store.prepareAutoModSamples(id,request.server,
                    request.storageVersion,request.channel,wire,selective);
            if(!currentEvent(request)||!LuaArchiveIdentity.currentNative(context,request.archiveWire)) {
                metrics.inc(EFFECTS_SKIPPED);
                finishSlot(request.slot);return;
            }
            Bundle data=request.sampleReplay;
            request.sampleReplay=null;
            if(passive) {
                request.storageVersion=revision.version;
                Bundle completed=new Bundle();
                completed.putString(EXTRA_SCRIPT_ID,id);
                completed.putString(EXTRA_STATUS,"OK");
                completed.putStringArrayList(EXTRA_ACTIONS,new ArrayList<>(
                        java.util.Arrays.asList("store",LuaAutoModSamples.DONE,"0,0")));
                completeEvent(request,completed);
                return;
            }
            Message message=Message.obtain(null,REQUEST_EVENT);
            message.setData(data);
            sendEvent(message,request,revision,true,null);
        } catch(IOException failure) {
            metrics.inc(STORAGE_FAILURE);
            sentStorage.remove(id);
            failEvent(request,"AutoMod samples unavailable: "+failure.getMessage());
        }
    }

    private void deliverCommittedActions(Pending request, ArrayList<String> actions) {
        try {
            Script script = store.find(request.scriptId);
            // Committed decision survives VM reload, not revoked consent or network.
            boolean committed=request.durableDecisionCommitted&&running&&
                    request.autoPolicy==currentInboxPolicy(request.scriptId)&&
                    !console.isPaused(request.server)&&console.generation(request.server)==request.generation;
            if ((!currentEvent(request)&&!committed) || script == null || !script.isEnabledOn(request.server)) {
                metrics.inc(EFFECTS_SKIPPED);
                return;
            }
            if (request.archiveWire != null && !LuaArchiveIdentity.currentNative(context, request.archiveWire)) {
                metrics.inc(EFFECTS_SKIPPED);
                return;
            }
            applyCommittedActions(request, script, actions);
            recordCompletion(request);
        } finally {
            finishSlot(request.slot);
        }
    }

    private void applyCommittedActions(Pending request, Script script,
                                          ArrayList<String> actions) {
        String id = script.id;
        List<AutoEffect> automatic=new ArrayList<>();
        int policy=automaticEffect(script,request)?
                (request.autoPolicy>=0?request.autoPolicy:captureInboxPolicy(script)):-1;
        for (int i = 0; i < actions.size(); i += 3) {
            String kind = actions.get(i);
            String target = actions.get(i + 1);
            String value = actions.get(i + 2);
            if(request.recovered&&!"log".equals(kind))continue;
            if ("log".equals(kind)) {
                store.recordLog(id, value);
                if(request.recovered)continue;
                console.log(request.server, script.name, value);
                // Bounded verified server-tab notice, including private warnings/denials.
                LuaAutoModReport.Notice report = LuaAutoModReport.notice(
                        request.event, request.server, request.channel, request.nick, value,
                        request.eventTimestamp, request.eventText);
                if (report != null) {
                    // Generic report; external scripts decide archiving.
                    if (!"moderation_log".equals(request.event))
                        enqueueWithData("moderation_log", request.server, request.channel,
                                request.nick, LuaAutoModReport.canonicalLine(value), script.name, request.eventTimestamp,
                                null,null,null,null,null,request.sourceId,null,null);
                    try {
                        ServerConnectionInfo connection = connection(request.server);
                        if (connection != null && connection.getApiInstance() instanceof ServerConnectionApi) {
                            ((ServerConnectionApi) connection.getApiInstance()).getServerConnectionData()
                                    .getServerStatusData().addMessage(report);
                            if (report.expectsDelivery() || report.isWarning()) {
                                if (request.autoModNotice != null) request.ambiguousAutoModNotice = true;
                                request.autoModNotice = report;
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Reporting never blocks IRC.
                    }
                }
            } else if ("send".equals(kind)) {
                // State already committed.
                io.post(() -> main.post(() ->
                        sendAuthorized(script, request, target, value)));
            } else if ("closepm".equals(kind)) {
                // Only local /lua mod close cleans its PVTs.
                if ("command".equals(request.event) &&
                        "mod close".equals(request.commandText.trim().toLowerCase(Locale.ROOT)) &&
                        target.isEmpty() && "1".equals(value))
                    closeScriptPrivateTabs(script, request.server);
            } else if ("pm".equals(kind) || "notice".equals(kind)) {
                boolean notice = "notice".equals(kind);
                if(automaticEffect(script,request))automatic.add(new AutoEffect(request,script.sha256,kind,target,value,policy));
                else io.post(() -> main.post(() ->
                        sendDirectAuthorized(script, request, target, value, notice)));
            } else if ("journal".equals(kind)) {
                // Journal plan already applied.
                continue;
            } else if ("jstats".equals(kind)) {
                if (!script.allowStorage || !"command".equals(request.event) || !target.isEmpty() || !"1".equals(value)) continue;
                io.post(() -> {
                    String result = journal.status(script.id, request.server) + " " +
                            metrics.count(INPUT_FULL) + " " +
                            metrics.count(SLOT_FULL) + " " +
                            metrics.count(IPC_FAILED);
                    enqueueOnly("journal_status", request.server, "", "", result, "stats",
                            System.currentTimeMillis()/1000, script.id);
                });
            } else if ("export".equals(kind)||"rotate".equals(kind)||"archive".equals(kind)) {
                if(!script.allowStorage||!"command".equals(request.event)||!target.isEmpty())continue;
                boolean export="export".equals(kind);
                if(!("1".equals(value)||(export&&value.matches("hours:[1-9][0-9]{0,3}"))))continue;
                int hours="1".equals(value)?0:Integer.parseInt(value.substring(6));
                if(hours<=8760)exportJournal(script,request,kind,hours);
            } else if ("query".equals(kind)) {
                LuaIdentityQuery query = LuaIdentityQuery.parse(target, value);
                if (query != null && subscriptions.confirmed(id, request.server) &&
                        ("c".equals(query.kind) || script.allowUserInfo) &&
                        query.permitted(request.event, request.channel,
                                request.eventText, request.commandText) &&
                        (!"identity".equals(request.event) || query.continues(request.identityQuery))) {
                    if (!enqueueWithData("identity", request.server, query.channel, "", "",
                            query.token,request.eventTimestamp,id,null,null,null,query,"",null,null))
                        store.recordLog(id, "Identity query not queued: " + query.token);
                } else {
                    store.recordLog(id, "Identity query rejected: invalid scope, parameters or continuation");
                }
            } else if ("history".equals(kind)) {
                lookupHistoryForScript(script, request, target, value);
            } else if ("store".equals(kind) || "erase".equals(kind)) {
                // Atomic state already committed.
                continue;
            } else if ("show".equals(kind) || "list".equals(kind)) {
                store.recordOutput(id, target, value, "list".equals(kind));
                if ("command".equals(request.event) || "identity".equals(request.event) ||
                        "journal_status".equals(request.event)) {
                    try {
                        ServerConnectionInfo conn = connection(request.server);
                        if(conn!=null&&conn.isConnected()){
                            String localText=value.replace('\n',' ').replace('\r',' ');
                            if("list".equals(kind))localText=localText.substring(0,Math.min(180,localText.length()));
                            emitConsole(conn,"[Lua: "+script.name+"] "+target+": "+localText);
                        }
                    } catch (RuntimeException ignored) {
                        // Local output, disconnect safe.
                    }
                }
            } else if ("mask".equals(kind)) {
                // Only explicit joined channel on this network.
                if (MaskFinderCommandPolicy.permits(script, request.server,
                        request.event, request.channel, request.commandText, target, value)) {
                    MaskFinderManager.get(context).startSearch(
                            script.id, request.server, target, value);
                }
            } else if ("who".equals(kind) || "kick".equals(kind) ||
                    "ban".equals(kind) || "mode".equals(kind) ||
                    "mute".equals(kind) || "tban".equals(kind) || "tmute".equals(kind) ||
                    "kban".equals(kind) || "ktban".equals(kind) ||
                    "blkmod".equals(kind) || ("eject".equals(kind) || "ejectr".equals(kind))) {
                final String operation = kind;
                if ("who".equals(operation)) {
                    io.post(() -> performIrcAction(script.id, request, operation, target, value, null));
                } else if(automaticEffect(script,request)) {
                    automatic.add(new AutoEffect(request,script.sha256,operation,target,value,policy));
                } else {
                    // Keep manual and generic safeguards.
                    io.post(() -> scheduleModeration(script.id, request,
                            operation, target, value));
                }
            } else {
                store.fail(id, "Lua returned an unsupported action");
                reloadActive();
                return;
            }
        }
        if(!automatic.isEmpty())enqueueAutoEffects(script,request,automatic);
    }

    private void exportJournal(Script script,Pending request,String kind,int hours) {
        boolean export="export".equals(kind),rotate="rotate".equals(kind);
        String command=request.commandText.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");
        boolean verified=!export&&"harvester.lua".equals(script.name)&&
                (rotate?"harvester exportreset confirm":"harvester archive confirm").equals(command);
        long time=request.eventTimestamp>0?request.eventTimestamp:System.currentTimeMillis()/1000L;
        String network=export?journalNetworkName(request.server):null;
        io.post(()->{
            try {
                String name=export?network:journalNetworkName(request.server);
                if(verified) {
                    File archive=rotate?journal.rotateArchive(script.id,request.server):
                            journal.latestArchive(script.id,request.server);
                    String filename=LuaScriptJournal.archiveExportName(script.name,name,archive);
                    main.post(()->{
                        try {LuaJournalExportActivity.open(context,script.id,request.server,archive.getName(),filename);}
                        catch(RuntimeException error) {console.log(request.server,script.name,
                                "Lua journal save unavailable; archive retained");}
                    });
                    return;
                }
                File snapshot=export?journal.snapshot(script.id,request.server,script.name,name,hours,time):
                        rotate?journal.rotate(script.id,request.server,script.name,name):
                                journal.snapshotLastArchive(script.id,request.server,script.name,name);
                main.post(()->{
                    try {journal.share(snapshot);}
                    catch(RuntimeException error) {console.log(request.server,script.name,export?
                            "Lua journal export unavailable":"Lua archived journal share unavailable; archive retained");}
                });
            } catch(IOException error) {
                console.log(request.server,script.name,(export?"Lua journal export failed: ":
                        "Lua archived journal operation failed: ")+error.getMessage());
            }
        });
    }

    private String journalNetworkName(String server) {
        try {
            ServerConnectionInfo connection = connection(server);
            return connection == null ? null : connection.getName();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void sendAuthorized(Script snapshot, Pending request,
                                String target, String text) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return;
        Script current = store.find(snapshot.id);
        if (!LuaActionPolicy.permitsSend(current, request.server, request.channel,
                request.event, target, text)) return;

        long now = SystemClock.elapsedRealtime();
        String scriptNetwork = snapshot.id + ":" + request.server;
        if (now - lastScriptSend.getOrDefault(scriptNetwork, -SEND_INTERVAL_MS) <
                SEND_INTERVAL_MS ||
                now - lastServerSend.getOrDefault(request.server, -SERVER_INTERVAL_MS) <
                        SERVER_INTERVAL_MS) return;
        try {
            ServerConnectionInfo conn = connection(request.server);
            if (conn == null || !conn.isConnected() || conn.getApiInstance() == null) return;
            // Only reply to incoming conversation on approved server; no raw commands.
            conn.getApiInstance().sendMessage(target, text, null, null);
            lastScriptSend.put(scriptNetwork, now);
            lastServerSend.put(request.server, now);
        } catch (RuntimeException ignored) {
            // Contain script failures.
        }
    }

    /** Revalidate delayed effects; old nick history does not authorize commands. */
    private boolean currentAutoModSender(Script script,Pending request,
                                         ServerConnectionInfo connection,IRCConnection api,String nick) {
        if(!v4Script(script)||!"message".equals(request.event))return true;
        ServerConnectionData live=api.getServerConnectionData();
        IrcIdentityCache cache=live.getIdentityCache();
        Identity current=cache.get(nick);
        String[] captured=request.archiveCapture;
        boolean valid=script.allowUserInfo&&current!=null&&captured!=null&&
                captured.length==LuaArchiveIdentity.CAPTURE_FIELDS&&
                connection.getIdentityArchiveNetwork().equals(captured[5])&&
                live.getSupportList().getCaseMapping().name().equals(captured[6])&&
                Long.toString(IdentityArchive.generation()).equals(captured[7])&&
                isSelf(live.getSupportList().getCaseMapping(),nick,request.nick)&&
                sameObservedSender(request.senderMembership,
                        cache.membershipToken(request.channel,nick),captured,current.ident,current.host,
                        current.account,current.accountKnown);
        if(!valid) {
            metrics.inc(STALE_MODERATION_TARGET);
            store.recordLog(script.id,"AutoMod: destinatario non piu verificabile; azione non inviata");
        }
        return valid;
    }

    /** PVT/NOTICE only to channel sender. */
    private void sendDirectAuthorized(Script snapshot, Pending request,
                                      String target, String text, boolean notice) {
        sendDirectAuthorized(snapshot,request,target,text,notice,false);
    }

    /** Positive=retry, zero=sent, negative=rejected. */
    private long sendDirectAuthorized(Script snapshot, Pending request,
                                     String target, String text, boolean notice,boolean defer) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return -1L;
        Script current = store.find(snapshot.id);
        try {
            ServerConnectionInfo conn = connection(request.server);
            if (conn == null || !conn.isConnected() ||
                    !(conn.getApiInstance() instanceof IRCConnection)) return -1L;
            IRCConnection api = (IRCConnection) conn.getApiInstance();
            if (!LuaActionPolicy.permitsDirectReply(current, request.server,
                    request.channel, request.event, request.nick, target, text,
                    api.getServerConnectionData().getSupportList().getCaseMapping()))
                return -1L;
            if (!api.getServerConnectionData().getSupportList()
                    .getSupportedChannelTypes().contains(request.channel.charAt(0)) ||
                    !isNickPresent(conn, request.channel, target))
                return -1L;
            if(!currentAutoModSender(current,request,conn,api,target))return -1L;
            long now = SystemClock.elapsedRealtime();
            String scriptNetwork = snapshot.id + ":" + request.server;
            long delay=Math.max(SEND_INTERVAL_MS-(now-lastScriptSend.getOrDefault(scriptNetwork,-SEND_INTERVAL_MS)),
                    SERVER_INTERVAL_MS-(now-lastServerSend.getOrDefault(request.server,-SERVER_INTERVAL_MS)));
            if(delay>0)return defer?delay:-1L;
            boolean automatic=automaticEffect(current,request);
            boolean opened=conn.hasOpenConversation(target);
            io.mrarm.chatlib.ResponseCallback<Void> success=ignored -> {
                if(automatic) {
                    metrics.inc(AUTO_TRANSPORT_WRITTEN);
                    logModerationSent(conn,current,request,request.channel,
                            notice?"NOTICE":"AVVISO PVT",target,"");
                }
                if(!notice&&!opened)conn.whenNewPrivateTabVisible(target,()->main.post(() -> {
                    if(conn.hasOpenConversation(target)) {
                        privateTabs.track(request.server,snapshot.id,target);
                        watchScriptPrivateTabs(conn,request.server);
                    }
                }));
            };
            io.mrarm.chatlib.ResponseErrorCallback failure=ignored -> {
                if(automatic)autoTransportFailed(conn,current,request,notice?"NOTICE":"AVVISO PVT");
            };
            if(notice)api.sendNotice(target,text,success,failure);
            else api.sendMessage(target,text,success,failure);
            if(automatic)metrics.inc(AUTO_TRANSPORT_REQUESTED);
            lastScriptSend.put(scriptNetwork, now);
            lastServerSend.put(request.server, now);
            return 0L;
        } catch (RuntimeException ignored) {
            // Handle stale nick/disconnect.
        }
        return -1L;
    }

    /** Track manual tab closure. */
    private void watchScriptPrivateTabs(ServerConnectionInfo connection, String server) {
        PrivateTabWatcher old = privateTabWatchers.get(server);
        if (old != null && old.connection == connection) return;
        if (old != null)
            old.connection.removeOnChannelListChangeListener(old.listener);
        java.util.concurrent.atomic.AtomicReference<List<String>> previous =
                new java.util.concurrent.atomic.AtomicReference<>(connection.getChannels());
        ServerConnectionInfo.ChannelListChangeListener listener = (changed, channels) ->
                main.post(() -> {
                    // Resolve only the aliases confirmed by the central PVT router.
                    privateTabs.reconcile(server,previous.getAndSet(channels),channels,
                            changed::resolveOpenPrivateAlias);
                    if (!privateTabs.hasTracked(server)) unwatchScriptPrivateTabs(server);
                });
        connection.addOnChannelListChangeListener(listener);
        privateTabWatchers.put(server, new PrivateTabWatcher(connection, listener));
    }

    private void unwatchScriptPrivateTabs(String server) {
        PrivateTabWatcher watcher = privateTabWatchers.remove(server);
        if (watcher != null)
            watcher.connection.removeOnChannelListChangeListener(watcher.listener);
    }

    private boolean isAutoModPrivateTab(String networkId, String nick) {
        String scriptId = privateTabs.ownerScriptId(networkId, nick);
        Script owner = scriptId == null ? null : store.find(scriptId);
        return owner != null && ("automod_unificato.lua".equals(owner.name) ||
                "automod_v4.lua".equals(owner.name) ||
                "automod_antiripetizione.lua".equals(owner.name));
    }

    /** Approved cross-network tab close; no IRC. */
    public void showPrivateCloseDialog(Activity activity) {
        main.post(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            final List<ServerConnectionInfo> owners = new ArrayList<>();
            final List<String> nicks = new ArrayList<>();
            final List<String> labels = new ArrayList<>();
            for (ServerConnectionInfo conn : ServerConnectionManager
                    .getInstance(context).getConnections()) {
                List<String> channels = conn.getChannels();
                if (channels == null) continue;
                for (String nick : channels) {
                    if (nick == null || nick.isEmpty() ||
                            "#&+!".indexOf(nick.charAt(0)) >= 0) continue;
                    owners.add(conn);
                    nicks.add(nick);
                    labels.add(nick + "  ·  " + conn.getName() +
                            (isAutoModPrivateTab(conn.getUUID().toString(), nick)
                                    ? "  (AutoMod)" : ""));
                }
            }
            if (nicks.isEmpty()) {
                new AlertDialog.Builder(activity)
                        .setTitle(lua_close_pvt_title)
                        .setMessage(lua_close_pvt_empty)
                        .setPositiveButton("OK", null).show();
                return;
            }
            final boolean[] selection = new boolean[nicks.size()];
            for (int i = 0; i < selection.length; i++)
                selection[i] = isAutoModPrivateTab(
                        owners.get(i).getUUID().toString(), nicks.get(i));
            AlertDialog.Builder builder =
                    new AlertDialog.Builder(activity)
                            .setTitle(lua_close_pvt_title);
            Context dialogContext = builder.getContext();
            LinearLayout root = new LinearLayout(dialogContext);
            root.setOrientation(LinearLayout.VERTICAL);
            ListView list = new ListView(dialogContext);
            list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
            list.setAdapter(new android.widget.ArrayAdapter<>(dialogContext,
                    android.R.layout.simple_list_item_multiple_choice, labels));
            Rect visible = new Rect();
            activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
            float density = dialogContext.getResources().getDisplayMetrics().density;
            int available = visible.height() > 0 ? visible.height()
                    : dialogContext.getResources().getDisplayMetrics().heightPixels;
            int rowHeight = Math.round(56 * density);
            int listHeight = Math.min(rowHeight * labels.size(),
                    Math.max(rowHeight, (int) (available * 0.55f)));
            root.addView(list, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, listHeight, 1f));
            LinearLayout actions = new LinearLayout(dialogContext);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
            AppCompatButton selectAll = privateCloseButton(dialogContext);
            AppCompatButton cancel = privateCloseButton(dialogContext);
            AppCompatButton close = privateCloseButton(dialogContext);
            cancel.setText(action_cancel);
            for (Button button : new Button[]{selectAll, cancel, close})
                actions.addView(button, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            root.addView(actions, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            AlertDialog dialog = builder.setView(root).create();
            Runnable refresh = () -> {
                int count = 0;
                for (boolean item : selection) if (item) count++;
                selectAll.setText(count == selection.length ? lua_close_pvt_deselect_all
                        : lua_close_pvt_select_all);
                close.setText(activity.getString(lua_close_pvt_selected_count, count));
                close.setEnabled(count > 0);
            };
            for (int i = 0; i < selection.length; i++) list.setItemChecked(i, selection[i]);
            list.setOnItemClickListener((parent, view, position, id) -> {
                selection[position] = list.isItemChecked(position);
                refresh.run();
            });
            selectAll.setOnClickListener(v -> {
                boolean all = true;
                for (boolean item : selection) if (!item) { all = false; break; }
                for (int i = 0; i < selection.length; i++) {
                    selection[i] = !all;
                    list.setItemChecked(i, !all);
                }
                refresh.run();
            });
            cancel.setOnClickListener(v -> dialog.dismiss());
            close.setOnClickListener(v -> {
                int attempted = 0, closed = 0;
                for (int i = 0; i < selection.length; i++) {
                    if (!selection[i]) continue;
                    attempted++;
                    ServerConnectionInfo conn = owners.get(i);
                    String nick = nicks.get(i);
                    try {
                        if (conn.hasOpenConversation(nick)) {
                            conn.closePrivateConversation(nick, "");
                            if (!conn.hasOpenConversation(nick)) closed++;
                        }
                    } catch (RuntimeException ignored) {
                        // Continue approved selection.
                    }
                }
                for (ServerConnectionInfo conn : owners)
                    privateTabs.prune(conn.getUUID().toString(), conn.getChannels());
                Toast.makeText(activity,
                        activity.getString(lua_close_pvt_result,
                                closed, attempted - closed), Toast.LENGTH_LONG).show();
                dialog.dismiss();
            });
            refresh.run();
            dialog.show();
        });
    }

    private static AppCompatButton privateCloseButton(Context context) {
        AppCompatButton button = new AppCompatButton(
                context, null, android.R.attr.borderlessButtonStyle);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(0, button.getPaddingTop(), 0, button.getPaddingBottom());
        button.setSingleLine(false);
        button.setTextColor(StyledAttributesHelper.getColor(
                context, R.attr.colorAccent, button.getCurrentTextColor()));
        return button;
    }

    /** Local close; no IRC/history changes. */
    private void closeScriptPrivateTabs(Script script, String server) {
        try {
            ServerConnectionInfo connection = connection(server);
            if (connection == null) return;
            List<String> owned = privateTabs.take(server, script.id, connection.getChannels());
            if (!privateTabs.hasTracked(server)) unwatchScriptPrivateTabs(server);
            for (String nick : owned)
                if (connection.hasOpenConversation(nick))
                    connection.closePrivateConversation(nick, "");
            emitConsole(connection, "[Lua: " + script.name + "] PVT aperti dallo script chiusi: " +
                    owned.size());
        } catch (RuntimeException ignored) {
            // Ignore obsolete tab errors.
        }
    }

    /** Worker bounds and revalidates pending effects. */

    private static boolean automaticEffect(Script script,Pending request) {
        return queuedAutoMod(script)&&"message".equals(request.event);
    }

    private void clearModerationQueues() {
        moderationPacer.clear();
        metrics.add(AUTO_EFFECT_INVALIDATED,autoEffects.clear());
    }

    private void clearModerationQueues(String server) {
        moderationPacer.clearServer(server);
        metrics.add(AUTO_EFFECT_INVALIDATED,autoEffects.clearServer(server));
    }

    private void enqueueAutoEffects(Script script,Pending request,List<AutoEffect> effects) {
        final boolean sanction=effects.stream().anyMatch(effect -> !effect.direct());
        if(!io.post(() -> {
            Entry<AutoEffect> head=autoEffects.offerBatch(request.server,sanction,effects);
            metrics.add(AUTO_EFFECT_QUEUED,effects.size());
            if(head!=null)runAutoEffect(head);
        })) {
            metrics.add(AUTO_EFFECT_INVALIDATED,effects.size());
            store.recordLog(script.id,"AutoMod: moderation worker unavailable");
        }
    }

    private Script currentAutoEffect(Entry<AutoEffect> head) {
        if(!autoEffects.isHead(head))return null;
        AutoEffect effect=head.effect;
        Pending request=effect.request;
        Script script=store.find(request.scriptId);
        if(!running||console.isPaused(request.server)||console.generation(request.server)!=request.generation||
                effect.policy<0||effect.policy!=currentInboxPolicy(request.scriptId)||!queuedAutoMod(script)||!script.allowUserInfo||
                !script.isEnabledOn(request.server)||!effect.hash.equals(script.sha256)||
                !LuaArchiveIdentity.currentNative(context,request.archiveWire)||
                (effect.direct()?!script.allowSend:!script.allowModeration))return null;
        return script;
    }

    private enum AutoEffectResult { SUBMITTED, REJECTED, INVALIDATED }

    private void finishAutoEffect(Entry<AutoEffect> head,AutoEffectResult result) {
        if(!autoEffects.isHead(head))return;
        metrics.inc(result==AutoEffectResult.SUBMITTED?AUTO_EFFECT_HANDLED:
                result==AutoEffectResult.REJECTED?AUTO_EFFECT_REJECTED:
                        AUTO_EFFECT_INVALIDATED);
        if(result!=AutoEffectResult.SUBMITTED) {
            Pending request=head.effect.request;
            String reason=result==AutoEffectResult.REJECTED?"non inviata":"invalidata";
            store.recordLog(request.scriptId,"AutoMod: "+head.effect.kind+" "+reason);
            main.post(() -> {
                try {
                    ServerConnectionInfo connection=connection(request.server);
                    recordAutoModFailure(connection,request,head.effect.kind,reason);
                } catch(RuntimeException ignored) { }
            });
        }
        Entry<AutoEffect> next=autoEffects.complete(head);
        if(next!=null&&!io.post(() -> runAutoEffect(next)))clearModerationQueues(head.server);
    }

    private void waitAutoEffect(Entry<AutoEffect> head,long delay) {
        if(!autoEffects.isHead(head))return;
        metrics.inc(AUTO_EFFECT_WAIT);
        if(!io.postDelayed(() -> runAutoEffect(head),Math.max(1L,delay)))clearModerationQueues(head.server);
    }

    private boolean sanctionWarningHasPriority(Entry<AutoEffect> head) {
        if(head.sanction)return false;
        Entry<AutoEffect> priority=autoEffects.sanctionHead(head.server);
        return priority!=null&&priority.effect.direct()&&currentAutoEffect(priority)!=null;
    }

    /** One head per lane; sanction warning precedes standalone warning. */
    private void runAutoEffect(Entry<AutoEffect> head) {
        if(!autoEffects.isHead(head))return;
        if(currentAutoEffect(head)==null) {finishAutoEffect(head,AutoEffectResult.INVALIDATED);return;}
        AutoEffect effect=head.effect;
        Pending request=effect.request;
        if(effect.direct()) {
            if(sanctionWarningHasPriority(head)){waitAutoEffect(head,LuaModerationPacer.SPACING_MS);return;}
            if(!main.post(() -> {
                Script script=currentAutoEffect(head);
                if(script==null) {
                    io.post(() -> finishAutoEffect(head,AutoEffectResult.INVALIDATED));return;
                }
                if(sanctionWarningHasPriority(head)) {
                    io.post(() -> waitAutoEffect(head,LuaModerationPacer.SPACING_MS));return;
                }
                long delay=sendDirectAuthorized(script,request,effect.target,effect.value,
                        "notice".equals(effect.kind),true);
                io.post(() -> {
                    if(delay>0)waitAutoEffect(head,delay);
                    else finishAutoEffect(head,delay<0?AutoEffectResult.REJECTED:AutoEffectResult.SUBMITTED);
                });
            }))finishAutoEffect(head,AutoEffectResult.INVALIDATED);
            return;
        }
        long now=SystemClock.elapsedRealtime();
        long remaining=moderationPacer.remainingDelay(head.server,now);
        if(remaining>0){waitAutoEffect(head,remaining);return;}
        Slot slot=moderationPacer.reserve(head.server,request.scriptId,now);
        if(slot==null){waitAutoEffect(head,LuaModerationPacer.SPACING_MS);return;}
        if(!io.postDelayed(() -> {
            long retry=0;
            AutoEffectResult result=AutoEffectResult.INVALIDATED;
            try {
                if(!autoEffects.isHead(head))return;
                if(currentAutoEffect(head)!=null) {
                    long due=moderationPacer.remainingDelay(head.server,SystemClock.elapsedRealtime());
                    if(!moderationPacer.isCurrent(slot)||moderationPacer.isExpired(slot,SystemClock.elapsedRealtime()))
                        retry=Math.max(1L,due);
                    else if(due>0)retry=due;
                    else result=performIrcAction(request.scriptId,request,effect.kind,effect.target,effect.value,slot)?
                            AutoEffectResult.SUBMITTED:AutoEffectResult.REJECTED;
                }
            } finally {moderationPacer.complete(slot);}
            if(retry>0)waitAutoEffect(head,retry);
            else finishAutoEffect(head,result);
        },slot.delayMs)) {
            moderationPacer.complete(slot);finishAutoEffect(head,AutoEffectResult.INVALIDATED);
        }
    }

    private void scheduleModeration(String scriptId, Pending request, String kind,
                                    String channel, String value) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return;
        Script script = store.find(scriptId);
        if (("eject".equals(kind) || "ejectr".equals(kind)) ?
                !scopedEject(script, request.server, request.channel,
                        request.event, channel) :
                !scoped(script, request.server, request.channel,
                        request.event, channel, true)) return;
        Slot slot = moderationPacer.reserve(
                request.server, scriptId, SystemClock.elapsedRealtime());
        if (slot == null) {
            store.recordLog(scriptId, "Moderation queue full or too old; action not scheduled");
            return;
        }
        if(!io.postDelayed(() -> runScheduledModeration(scriptId,request,kind,channel,value,slot),slot.delayMs))
            moderationPacer.complete(slot);
    }

    private void runScheduledModeration(String scriptId,Pending request,String kind,String channel,
                                        String value,Slot slot) {
        if(!moderationPacer.isCurrent(slot))return;
        boolean deferred=false;
        try {
            if(console.isPaused(request.server)||console.generation(request.server)!=request.generation||
                    request.epoch!=identityEpoch.get())return;
            long now=SystemClock.elapsedRealtime();
            if(moderationPacer.isExpired(slot,now)) {
                store.recordLog(scriptId,"Moderation action expired in queue");return;
            }
            long delay=moderationPacer.remainingDelay(request.server,now);
            if(delay>0) {
                deferred=io.postDelayed(() -> runScheduledModeration(scriptId,request,kind,channel,value,slot),delay);
                return;
            }
            performIrcAction(scriptId,request,kind,channel,value,slot);
        } finally {if(!deferred)moderationPacer.complete(slot);}
    }

    /** Derive full manual plan before KICK removes live membership. */
    private void performEject(ServerConnectionInfo connection, IRCConnection api,
                              Script script, String channel, String value,
                              boolean realMask, Pending request, Slot slot,
                              boolean allowWhois) {
        if (value == null) return;
        String[] parts = value.split("\\t", -1);
        if (parts.length != 2) return;
        String nick = parts[0], reason = parts[1];
        if (!validNick(nick) ||
                !validReason(reason)) return;
        NickWithPrefix member = findMember(connection, channel, nick);
        if (!liveTargetAllowed(connection.isConnected(),
                hasOperatorPrivileges(connection, channel, false),
                member != null,
                isSelf(
                        api.getServerConnectionData().getSupportList().getCaseMapping(),
                        nick, connection.getUserNick()), nick) ||
                !ejectableTarget(member)) return;

        Identity identity =
                api.getServerConnectionData().getIdentityCache().get(nick);
        String suffix = identity == null ? null :
                revisedHost(identity.host);
        if ((suffix == null || (realMask && identity.realname == null)) &&
                allowWhois && slot != null) {
            requestEjectWhois(connection, api, script, channel, value, nick, identity,
                    request, slot, realMask);
            return;
        }
        if (suffix == null) {
            ejectFailure(connection, script.id, realMask, "target host absent or invalid");
            return;
        }
        String account = identity.accountKnown ? identity.account : null;
        if (account != null && ("*".equals(account) || "0".equals(account)))
            account = null;
        if (account != null && !validNick(account)) {
            ejectFailure(connection, script.id, realMask, "invalid account");
            return;
        }
        Dialect dialect = new Dialect(
                api.getServerConnectionData().getSupportList().getExtban(),
                api.getServerConnectionData().getSupportList().getAccountExtban());
        if (realMask && (timedEjectHostMasks(dialect, suffix) == null ||
                !"a:".equals(dialect.matching('a')))) {
            killFailure(connection, script.id, "RealMask extbans unsupported");
            return;
        }
        // Scoped acting extbans expire after 6h; never toggle channel +N.
        List<String> timedHostMasks = realMask
                ? timedEjectRealMasks(dialect, suffix, identity.realname)
                : timedEjectHostMasks(dialect, suffix);
        if (realMask && timedHostMasks == null) {
            killFailure(connection, script.id, identity.realname == null ?
                    "realname unavailable" : "realname invalid or unsupported");
            return;
        }
        final String hostDuration = EJECT_HOST_DURATION;
        if (timedHostMasks == null ||
                (account != null && !"R:".equals(dialect.matching('R'))) ||
                timedHostMasks.size() != 2 ||
                dialect.timedCommand(channel, hostDuration, timedHostMasks.get(0)) == null ||
                dialect.timedCommand(channel, hostDuration, timedHostMasks.get(1)) == null ||
                (realMask && !validRealMaskCommands(channel, timedHostMasks))) {
            ejectFailure(connection, script.id, realMask, "timed host extbans unsupported");
            return;
        }
        // Observed account bans permanent; host TBANs expire.
        List<String> masks = new ArrayList<>();
        if (account != null) masks.add("R:" + account);
        masks.add(nick + "!*@*");
        if (account != null && !account.equalsIgnoreCase(nick))
            masks.add(account + "!*@*");

        // No manual sends before foreground approval of edited plan.
        List<String> commands = new ArrayList<>();
        if (realMask) {
            OperatorCommandComposer.State state =
                    new OperatorCommandComposer.State();
            state.channel = channel;
            state.nick = nick;
            state.ident = identity.ident;
            state.host = identity.host;
            state.realname = identity.realname;
            state.account = account;
            boolean voice = targetHasVoice(member);
            state.currentModes.put('v', voice);
            OperatorCommandComposer.Result plan =
                    OperatorCommandComposer.buildKill(state, dialect, voice, reason);
            if (plan.error != null) {
                killFailure(connection, script.id, plan.error);
                return;
            }
            commands.addAll(plan.commands);
        } else {
            for (String mask : timedHostMasks)
                commands.add("TBAN " + channel + " " + hostDuration + " " + mask);
            if (targetHasVoice(member))
                commands.add("MODE " + channel + " -v " + nick);
            commands.add("KICK " + channel + " " + nick + " :" + reason);
            for (String mask : masks)
                commands.add("MODE " + channel + " +b " + mask);
        }
        IrcIdentityCache cache = api.getServerConnectionData().getIdentityCache();
        Object membership = cache.membershipToken(channel, nick);
        if (membership == null) {
            ejectFailure(connection, script.id, realMask, "target continuity unavailable");
            return;
        }
        long registration = api.getServerConnectionData().getRegistrationTimeMillis();
        String extban = api.getServerConnectionData().getSupportList().getExtban();
        String accountExtban = api.getServerConnectionData().getSupportList().getAccountExtban();
        main.post(() -> {
            Activity activity = WarningHelper.getActivity();
            if (!LuaEjectConfirmation.show(activity, realMask, connection.getName(), channel,
                    nick, identity, commands, approved -> io.post(() -> scheduleConfirmedEject(
                            connection, api, script, request, channel, nick, realMask,
                            identity, membership, registration, extban, accountExtban, approved)),
                    () -> emitConsole(connection, (realMask ? "Kill: " : "Espelli: ") +
                            context.getString(lua_eject_cancelled)))) {
                ejectFailure(connection, script.id, realMask,
                        "confirmation unavailable or another confirmation is open");
            }
        });
    }

    private boolean ejectContextCurrent(ServerConnectionInfo connection, IRCConnection api,
                                        Script original, Pending request, String channel,
                                        long registration, String extban, String accountExtban) {
        Script current = store.find(original.id);
        return request.epoch == identityEpoch.get() && !console.isPaused(request.server) &&
                console.generation(request.server) == request.generation &&
                current != null && Objects.equals(original.sha256, current.sha256) &&
                scopedEject(current, request.server, request.channel, request.event, channel) &&
                connection.isConnected() && connection.getApiInstance() == api &&
                api.getServerConnectionData().getRegistrationTimeMillis() == registration &&
                Objects.equals(extban, api.getServerConnectionData().getSupportList().getExtban()) &&
                Objects.equals(accountExtban, api.getServerConnectionData().getSupportList().getAccountExtban());
    }

    /** Reserve pacing only after approval. */
    private void scheduleConfirmedEject(ServerConnectionInfo connection, IRCConnection api,
                                        Script script, Pending request, String channel,
                                        String nick, boolean realMask, Identity identity,
                                        Object membership, long registration, String extban,
                                        String accountExtban, List<String> approved) {
        Slot confirmed = moderationPacer.reserve(
                request.server, script.id, SystemClock.elapsedRealtime());
        if (confirmed == null) {
            ejectFailure(connection, script.id, realMask, "moderation queue full");
            return;
        }
        boolean scheduled = io.postDelayed(() -> {
            try {
                if (!moderationPacer.isCurrent(confirmed) ||
                        moderationPacer.isExpired(confirmed, SystemClock.elapsedRealtime()) ||
                        !ejectContextCurrent(connection, api, script, request, channel,
                                registration, extban, accountExtban)) {
                    ejectFailure(connection, script.id, realMask, "confirmation no longer current");
                    return;
                }
                NickWithPrefix live = findMember(connection, channel, nick);
                IrcIdentityCache cache = api.getServerConnectionData().getIdentityCache();
                if (!liveTargetAllowed(connection.isConnected(),
                        hasOperatorPrivileges(connection, channel, false),
                        live != null, isSelf(
                                api.getServerConnectionData().getSupportList().getCaseMapping(),
                                nick, connection.getUserNick()), nick) ||
                        !ejectableTarget(live) ||
                        membership != cache.membershipToken(channel, nick) ||
                        !LuaEjectPlan.sameIdentity(identity, cache.get(nick))) {
                    ejectFailure(connection, script.id, realMask,
                            "target or privileges changed; reopen confirmation");
                    return;
                }
                List<String> checked = LuaEjectPlan.validate(approved, channel, nick);
                if (checked == null) {
                    ejectFailure(connection, script.id, realMask, "invalid edited commands");
                    return;
                }
                int sent = 0;
                try {
                    for (String command : checked) {
                        // KICK removes membership; check it once, recheck consent/connection per line.
                        if (!ejectContextCurrent(connection, api, script, request, channel,
                                registration, extban, accountExtban) ||
                                !hasOperatorPrivileges(connection, channel, false))
                            throw new IllegalStateException("connection or privileges changed");
                        api.sendCommandRaw(command, null, null).get();
                        moderationPacer.dispatched(request.server,SystemClock.elapsedRealtime());
                        sent++;
                    }
                } catch (Exception failure) {
                    if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                    store.recordLog(script.id, "Manual moderation interrupted after " + sent +
                            "/" + checked.size() + " commands: " + failure.getClass().getSimpleName());
                }
                final int completed = sent;
                String result = "[Lua: " + script.name + "] " + channel + " - " + nick +
                        ": " + context.getString(lua_eject_sent, completed, checked.size()) +
                        "\n" + String.join("\n", checked.subList(0, completed));
                postConsole(connection,result);
            } catch (RuntimeException failure) {
                ejectFailure(connection, script.id, realMask, "confirmation unavailable");
            } finally {
                moderationPacer.complete(confirmed);
            }
        }, confirmed.delayMs);
        if (!scheduled) {
            moderationPacer.complete(confirmed);
            ejectFailure(connection, script.id, realMask, "moderation worker unavailable");
        }
    }

    private void killFailure(ServerConnectionInfo connection, String scriptId, String detail) {
        ejectFailure(connection, scriptId, true, detail);
    }

    private void ejectFailure(ServerConnectionInfo connection, String scriptId,
                              boolean realMask, String detail) {
        String error = (realMask ? "Kill: " : "Espelli: ") + detail +
                "; no moderation commands sent." +
                (realMask ? " Use Espelli manually if appropriate." : "");
        store.recordLog(scriptId, error);
        postConsole(connection,error);
    }

    /** Resume only original approved local command. */
    private boolean killWhoisCurrent(ServerConnectionInfo connection, IRCConnection api,
                                     Pending request, Slot slot) {
        return moderationPacer.isCurrent(slot) &&
                !moderationPacer.isExpired(slot, SystemClock.elapsedRealtime()) &&
                request.epoch == identityEpoch.get() &&
                !console.isPaused(request.server) &&
                console.generation(request.server) == request.generation &&
                connection.isConnected() && connection.getApiInstance() == api;
    }

    private void requestEjectWhois(ServerConnectionInfo connection, IRCConnection api,
                                  Script script, String channel, String value,
                                  String nick, Identity before,
                                  Pending request, Slot originalSlot,
                                  boolean realMask) {
        final String scriptId = script.id;
        IrcIdentityCache cache = api.getServerConnectionData().getIdentityCache();
        final Object membership = cache.membershipToken(channel, nick);
        final String knownIdent = before == null ? null : before.ident;
        final String knownHost = before == null ? null : before.host;
        if (membership == null && (knownIdent == null || knownHost == null)) {
            ejectFailure(connection, scriptId, realMask, "target continuity unavailable");
            return;
        }
        final long registration = api.getServerConnectionData().getRegistrationTimeMillis();
        postConsole(connection,(realMask?"Kill":"Espelli")+": WHOIS "+nick+" (identity incomplete)");
        api.sendWhois(nick, info -> io.post(() -> {
            if (!killWhoisCurrent(connection, api, request, originalSlot) ||
                    api.getServerConnectionData().getRegistrationTimeMillis() != registration) return;
            if (info == null || info.getNick() == null ||
                    !api.getServerConnectionData().getSupportList().getCaseMapping().equals(nick, info.getNick()) ||
                    (membership != null && membership != cache.membershipToken(channel, nick)) ||
                    !whoisMatchesKnownMask(knownIdent, knownHost,
                            info.getUser(), info.getHost()) || (realMask && info.getRealName() == null)) {
                ejectFailure(connection, scriptId, realMask, "WHOIS did not confirm the original target");
                return;
            }
            // Delayed replies re-enter ordered pacer.
            Slot resume = moderationPacer.reserve(
                    request.server, scriptId, SystemClock.elapsedRealtime());
            if (resume == null) {
                ejectFailure(connection, scriptId, realMask, "moderation queue full");
                return;
            }
            boolean accepted = io.postDelayed(() -> {
                try {
                    if (!moderationPacer.isCurrent(resume) ||
                            !killWhoisCurrent(connection, api, request, originalSlot) ||
                            api.getServerConnectionData().getRegistrationTimeMillis() != registration) return;
                    Script current = store.find(scriptId);
                    if (!scopedEject(current, request.server, request.channel,
                            request.event, channel)) return;
                    Identity observed =
                            api.getServerConnectionData().getIdentityCache().get(nick);
                    if ((membership != null && membership != cache.membershipToken(channel, nick)) ||
                            observed == null || !sameWhoisMask(
                            info.getUser(), info.getHost(), observed.ident, observed.host) ||
                            (realMask && !info.getRealName().equals(observed.realname))) {
                        ejectFailure(connection, scriptId, realMask, "target identity changed or WHOIS data unavailable");
                        return;
                    }
                    // Recheck membership, OP, extbans, masks; no second WHOIS.
                    performEject(connection, api, current, channel, value, realMask, request, resume, false);
                } catch (RuntimeException ignored) {
                    ejectFailure(connection, scriptId, realMask, "WHOIS continuation unavailable");
                } finally {
                    moderationPacer.complete(resume);
                }
            }, resume.delayMs);
            if (!accepted) moderationPacer.complete(resume);
        }), error -> io.post(() -> {
            if (killWhoisCurrent(connection, api, request, originalSlot))
                ejectFailure(connection, scriptId, realMask, "WHOIS failed or timed out");
        }));
    }

    /** Worker rechecks consent at execution. */
    private boolean performIrcAction(String scriptId, Pending request, String kind,
                                  String channel, String value, Slot slot) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return false;
        Script script = store.find(scriptId);
        boolean who = "who".equals(kind);
        if (("eject".equals(kind) || "ejectr".equals(kind)) ?
                !scopedEject(script, request.server, request.channel,
                        request.event, channel) :
                !scoped(script, request.server, request.channel,
                        request.event, channel, !who)) return false;
        try {
            ServerConnectionInfo connection = connection(request.server);
            if (connection == null || !connection.isConnected() ||
                    !(connection.getApiInstance() instanceof IRCConnection)) return false;
            IRCConnection api = (IRCConnection) connection.getApiInstance();
            if (!api.getServerConnectionData().getSupportList()
                    .getSupportedChannelTypes().contains(channel.charAt(0))) return false;
            try {
                api.getServerConnectionData().getJoinedChannelData(channel);
            } catch (NoSuchChannelException ignored) {
                return false;
            }

            long now = SystemClock.elapsedRealtime();
            String scriptNetwork = script.id + ":" + request.server;
            if (who) {
                if (!"refresh".equals(value)) return false;
                if (now - lastWho.getOrDefault(scriptNetwork, -WHO_INTERVAL_MS)
                        < WHO_INTERVAL_MS) return false;
                boolean whox = api.getServerConnectionData().getSupportList().isWhoxSupported();
                if (whox) api.getServerConnectionData().getIdentityCache().expectWhox();
                api.sendCommand("WHO", false, whox ?
                        new String[]{channel, "%tuhnfar," + IrcIdentityCache.whoxToken()} :
                        new String[]{channel}, null, null);
                lastWho.put(scriptNetwork, now);
                return true;
            }

            if (("eject".equals(kind) || "ejectr".equals(kind))) {
                performEject(connection, api, script, channel, value, "ejectr".equals(kind), request, slot, true);
                return false;
            }

            String nick = "";
            String reason = "";
            String mode = "";
            boolean blacklistOverride = "blkmod".equals(kind);
            String claimedAccount = "";
            if (blacklistOverride) {
                if (value == null) return false;
                String[] fields = value.split("\\t", -1);
                if (fields.length != 4) return false;
                nick = fields[0];
                claimedAccount = fields[1];
                mode = fields[3];
                switch (fields[2]) {
                    case "kick": kind = "kick"; break;
                    case "ban": kind = "ban"; break;
                    case "mute": kind = "mute"; break;
                    case "tban": kind = "tban"; break;
                    case "bankick": kind = "kban"; break;
                    case "tbankick": kind = "ktban"; break;
                    default: return false;
                }
                reason = "non ripetere";
            }
            boolean compound = "kban".equals(kind) || "ktban".equals(kind);
            if (blacklistOverride) {
                // Validate against live account, not Lua claim.
            } else if (compound) {
                if (value == null) return false;
                String[] fields = value.split("\\t", -1);
                if (fields.length != ("kban".equals(kind) ? 2 : 3)) return false;
                nick = fields[0];
                if ("ktban".equals(kind)) {
                    mode = fields[1];
                    reason = fields[2];
                } else reason = fields[1];
                if (!validReason(reason)) return false;
            } else if ("kick".equals(kind) || "mode".equals(kind) ||
                    "tban".equals(kind) || "tmute".equals(kind)) {
                int tab = value == null ? -1 : value.indexOf('\t');
                if (tab <= 0) return false;
                nick = value.substring(0, tab);
                if ("kick".equals(kind)) reason = value.substring(tab + 1);
                else mode = value.substring(tab + 1);
            } else if ("ban".equals(kind) || "mute".equals(kind)) {
                nick = value;
            } else return false;
            NickWithPrefix targetMember =
                    findMember(connection, channel, nick);
            if (!liveTargetAllowed(
                    connection.isConnected(),
                    hasOperatorPrivileges(connection, channel, false),
                    targetMember != null,
                    isSelf(
                            api.getServerConnectionData().getSupportList().getCaseMapping(),
                            nick, connection.getUserNick()),
                    nick)) return false;
            // Only V4 may moderate its voiced sender; blacklist needs exact live sender/account and both consents.
            Identity liveIdentity =
                    api.getServerConnectionData().getIdentityCache().get(nick);
            if(!currentAutoModSender(script,request,connection,api,nick))return false;
            if (blacklistOverride &&
                    !blacklistOverrideAllowed(script,
                            request.server, request.event, request.nick, nick,
                            claimedAccount, liveIdentity == null ? null :
                            liveIdentity.account, liveIdentity != null &&
                            liveIdentity.accountKnown,
                            api.getServerConnectionData().getSupportList()
                                    .getCaseMapping())) return false;
            boolean v4Voice = v4VoiceTarget(script, targetMember) &&
                    "message".equals(request.event) &&
                    isSelf(
                            api.getServerConnectionData().getSupportList().getCaseMapping(),
                            nick, request.nick);
            if (!"mode".equals(kind) && !blacklistOverride && !v4Voice &&
                    !unprivilegedTarget(targetMember)) return false;
            if ("kick".equals(kind)) {
                if (!validReason(reason)) return false;
                submitModerationCommand(connection,api,script,request,"KICK",true,
                        new String[]{channel,nick,reason},channel,"KICK",nick,"motivo: "+reason);
            } else if ("mode".equals(kind)) {
                if (!permittedMode(mode)) return false;
                submitModerationCommand(connection,api,script,request,"MODE",false,
                        new String[]{channel,mode,nick},channel,"MODE",nick,mode);
            } else {
                Identity identity=api.getServerConnectionData().getIdentityCache().get(nick);
                if(identity==null||!validBanHost(identity.host))return false;
                Dialect dialect=new Dialect(
                        api.getServerConnectionData().getSupportList().getExtban(),
                        api.getServerConnectionData().getSupportList().getAccountExtban());
                boolean mute="mute".equals(kind)||"tmute".equals(kind);
                boolean timed="tban".equals(kind)||"tmute".equals(kind)||"ktban".equals(kind);
                String mask="*!*@"+identity.host;
                // Keep host masks on compound/permanent bans.
                if(timed&&!compound&&v4Script(script)&&
                        validObservedAccount(identity.account,identity.accountKnown)&&
                        "R:".equals(dialect.matching('R')))mask="R:"+identity.account;
                String[] ban=restrictionArguments(dialect,channel,mask,mute,timed,mode);
                if(ban==null)return false;
                // Preflight before KICK.
                if(compound)submitModerationCommand(connection,api,script,request,"KICK",true,
                        new String[]{channel,nick,reason},channel,"KICK",nick,"motivo: "+reason);
                String operation=mute?"MUTE":"BAN";
                if(timed)operation+=" temporaneo";
                submitModerationCommand(connection,api,script,request,ban[0],false,
                        Arrays.copyOfRange(ban,1,ban.length),channel,operation,nick,timed?"durata: "+mode:"");
            }
            return true;
        } catch (RuntimeException ignored) {
            // Contain disconnect/partial-roster failures.
            return false;
        }
    }

}
