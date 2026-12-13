package io.mrarm.irc.lua;

import android.content.ComponentName;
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
import io.mrarm.chatlib.android.storage.SQLiteCompactionPolicy;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import java.util.Date;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.ChannelModeMessageInfo;
import io.mrarm.chatlib.dto.MessageList;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import java.util.Arrays;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.R;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.util.ChannelOperatorUtils;
import io.mrarm.irc.util.WarningHelper;
import io.mrarm.irc.util.StyledAttributesHelper;
import io.mrarm.irc.dialog.OperatorCommandComposer;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;

/**
 * Main-process gatekeeper for script capabilities.
 *
 * Lua never receives a Context, ChatApi, password, user@host or socket. Events
 * are copied into small IPC values. Even if a Lua script requests tiarca.send,
 * this class enforces current opt-in, server/target scope and a send rate limit.
 */
public final class LuaScriptDispatcher {
    private static LuaScriptDispatcher instance;
    private static final int MAX_PENDING_EVENTS = 32;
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
    // Generic journal: no moderation rules or subscriptions in the Android host.
    private final LuaScriptJournal journal;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread ioThread = new HandlerThread("tiarca-lua-ipc");
    private final Handler io;
    private final AtomicInteger sequence = new AtomicInteger();
    private final String observationSession = UUID.randomUUID().toString();
    private final java.util.concurrent.atomic.AtomicLong observationSequence = new java.util.concurrent.atomic.AtomicLong();
    private final LuaDispatchSlots dispatchSlots = new LuaDispatchSlots(MAX_PENDING_EVENTS);
    private final LuaEngineMetrics metrics = new LuaEngineMetrics();
    private final LuaAutoModInbox inbox;
    private final LuaScriptPolicyEpochs inboxPolicies = new LuaScriptPolicyEpochs();
    private final AtomicInteger inboxDepth = new AtomicInteger();
    // Worker only. Each membership is weakly shared by all its queued messages.
    private final LuaInboxMembership inboxMembership=new LuaInboxMembership();
    private final Map<String,Integer> inboxReady = new ConcurrentHashMap<>();
    private final Map<String,Long> inboxScheduled = new HashMap<>();
    // Only the tail range is open for extension. Earlier ranges are sealed
    // by serial commands/timers, not materialized into per-message slots.
    private final Map<String,LuaInboxBatch> inboxTails=new HashMap<>();
    private boolean inboxInitialized;
    // Coordinator worker only; live identity resolution never delays the IRC parser.
    private final LuaArchiveIdentity archiveIdentity = new LuaArchiveIdentity();
    // Coordinator worker only; the sandbox caches the last full committed revision.
    private final Map<String, Long> sentStorageVersions = new HashMap<>();
    private final AtomicInteger queuedEvents = new AtomicInteger();
    private final AtomicInteger ordinaryIngress = new AtomicInteger();
    private final AtomicInteger autoModIngress = new AtomicInteger();
    private final AtomicInteger autoModIngressPeak = new AtomicInteger();
    private final AtomicInteger harvesterIngress=new AtomicInteger();
    private final AtomicInteger harvesterIngressPeak=new AtomicInteger();
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final LuaEventSubscriptions subscriptions = new LuaEventSubscriptions();
    private final AtomicInteger identityEpoch = new AtomicInteger();
    // Main-looper only: one worker may queue many requests but execute just one.
    private final LuaCrashTracker crashTracker = new LuaCrashTracker();
    private final Map<String, Long> lastScriptSend = new HashMap<>();
    private final Map<String, Long> lastServerSend = new HashMap<>();
    // Main-thread only. Tabs opened by script PVTs, never pre-existing conversations.
    private final LuaPrivateTabTracker privateTabs = new LuaPrivateTabTracker();
    private final Map<String, PrivateTabWatcher> privateTabWatchers = new HashMap<>();
    // Accessed only on ioThread; scripts cannot bypass the ordered, bounded pacing.
    private final LuaModerationPacer moderationPacer = new LuaModerationPacer();
    private final LuaAutoModEffectQueue<AutoEffect> autoEffects=new LuaAutoModEffectQueue<>();
    // Worker only: space actual automatic command execution even after a stalled looper.
    private final LuaConsoleState console = new LuaConsoleState();
    // Main thread only. Scoped restarts do not replace other network VMs.
    private final Map<String, RestartBatch> restarts = new HashMap<>();
    private final Map<String, Long> lastWho = new HashMap<>();
    private final Runnable timerTick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            recoverMissingSandbox();
            io.post(inboxMembership::prune);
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
    // All fields below are main-looper only.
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
        LuaDispatchSlots.Ticket slot;
        int epoch;
        int autoPolicy=-1;
        boolean durableDecisionCommitted;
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

        Pending(String id, String server, String channel, String nick,
                String event, boolean isEvent, long generation) {
            this(id, server, channel, nick, event, isEvent, generation, "");
        }

        Pending(String id, String server, String channel, String nick,
                String event, boolean isEvent, long generation, String commandText) {
            this.scriptId = id;
            this.server = server;
            this.channel = channel;
            this.nick = nick;
            this.event = event;
            this.commandText = commandText;
            this.eventText = "";
            this.eventTimestamp = 0L;
            this.identityQuery = null;
            this.isEvent = isEvent;
            this.generation = generation;
        }

        Pending(String id, String server, String channel, String nick,
                String event, boolean isEvent, long generation, String commandText,
                String eventText, long eventTimestamp) {
            this(id, server, channel, nick, event, isEvent, generation, commandText,
                    eventText, eventTimestamp, null);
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
            // Do not retain the event text, sample replay Bundle, storage projection or slot.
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
    }

    public void start() {
        main.post(() -> {
            running = true;
            io.post(this::initializeInbox);
            reconcileBinding();
            main.removeCallbacks(timerTick);
            main.postDelayed(timerTick, TICK_INTERVAL_MS);
        });
    }

    public void stop() {
        main.post(() -> {
            running = false;
            invalidateInboxPolicy();
            main.removeCallbacks(timerTick);
            io.post(this::clearModerationQueues);
            abortRestarts();
            reconcileBinding();
        });
    }

    /** Called after a user enables/disables/imports/deletes a script. */
    public void reload() {
        main.post(() -> {
            running = true; // Allow on-demand script validation from Settings.
            refreshInboxPolicies();
            crashTracker.reset();
            crashGeneration++;
            // Automatic decisions remain valid for unchanged scripts. Manual
            // reservations and confirmation callbacks retain their reload guard.
            io.post(moderationPacer::invalidateReservations);
            abortRestarts();
            reconcileBinding();
            main.removeCallbacks(timerTick);
            main.postDelayed(timerTick, TICK_INTERVAL_MS);
            if (remote != null) {
                // Discard replies from the old script generation. A reset may
                // invalidate in-flight events but must not disable new scripts.
                clearPending();
                io.post(this::loadAll);
            }
        });
    }

    private void recoverMissingSandbox() {
        // A timer or new IRC connection cannot bypass the retry delay.
        reconcileBinding();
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
        metrics.inc(LuaEngineMetrics.Count.BIND_ATTEMPT);
        try {
            // Keep isolation; request importance without foreground capabilities.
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
        metrics.inc(LuaEngineMetrics.Count.BIND_FAILURE);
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
        // Queue reset/load before exposing the replacement to new event producers.
        synchronized (this) {
            io.post(() -> {
                synchronized (LuaScriptDispatcher.this) {
                    if (remote != replacement) return;
                }
                loadAll();
                if (gap != null && remote == replacement) notifySandboxGap(gap);
            });
            remote = replacement;
        }
    }

    private void notifySandboxGap(LuaEngineMetrics.Gap gap) {
        // Existing storage-scoped event, best effort, no new Lua capability.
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
        metrics.inc(LuaEngineMetrics.Count.SANDBOX_EXIT);
        recovery.failed(now);
        Pending active = pending.get(crashTracker.activeRequestId());
        ExitCheck check = new ExitCheck(sandboxIdentity, active,
                System.currentTimeMillis(), crashGeneration);
        sandboxIdentity = null;
        metrics.add(LuaEngineMetrics.Count.OUTAGE_SLOTS, clearPending());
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
        android.util.Log.i("TiarcaLua", detail);
        metrics.inc(result.category);
        Pending active = check.active;
        if (active != null && check.generation == crashGeneration) {
            LuaScriptStore.Script script = store.find(active.scriptId);
            if (script != null && script.enabled) {
                // A confirmed system kill is not a strike against a Lua script.
                // Unclassified deaths retain the bounded legacy crash guard.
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
        int cancelled = dispatchSlots.clearAndCount();
        metrics.add(LuaEngineMetrics.Count.CANCELLED_SLOTS, cancelled);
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
                metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
                finishSlot(value.slot);
            }
        }
    }

    private boolean sendMessage(Message message, Pending identity) {
        Messenger target = remote;
        if (target == null) return false;
        int id = sequence.incrementAndGet();
        message.replyTo = replies;
        message.getData().putInt(LuaDiagnosticService.EXTRA_REQUEST_ID, id);
        if (message.what == LuaDiagnosticService.REQUEST_LOAD)
            subscriptions.begin(identity.scriptId, "restart".equals(identity.event)
                    ? identity.server : "", id);
        pending.put(id, identity);
        try {
            target.send(message);
            return true;
        } catch (RemoteException error) {
            pending.remove(id);
            if (identity.isEvent) sentStorageVersions.remove(identity.scriptId);
            return false;
        }
    }

    /** Runs only on the coordinator worker; ordered before all subsequent events. */
    private void loadAll() {
        Messenger target = remote;
        if (target == null) return;
        subscriptions.clear();
        identityEpoch.incrementAndGet();
        inboxReady.clear();
        inboxScheduled.clear();
        inboxTails.clear();
        sentStorageVersions.clear();
        try {
            target.send(Message.obtain(null, LuaDiagnosticService.REQUEST_RESET));
        } catch (RemoteException error) {
            return;
        }
        for (LuaScriptStore.Script script : store.list()) {
            if (!script.enabled || script.serverIds.isEmpty()) continue;
            byte[] source;
            try {
                source = store.sourceBytes(script);
            } catch (IOException error) {
                store.fail(script.id, "Lua source changed or unavailable");
                continue;
            }
            Message request = Message.obtain(null, LuaDiagnosticService.REQUEST_LOAD);
            Bundle data = new Bundle();
            data.putString(LuaDiagnosticService.EXTRA_SCRIPT_ID, script.id);
            data.putByteArray(LuaDiagnosticService.EXTRA_SOURCE, source);
            request.setData(data);
            // Global VM load; use the first approved network only for
            // routing the existing diagnostic on load failure.
            String reportingNetwork=script.serverIds.get(0);
            Pending load=new Pending(script.id, reportingNetwork, "", "", "", false,
                    console.generation(reportingNetwork));
            load.epoch=identityEpoch.get();
            sendMessage(request,load);
        }
    }

    public void onMessage(ServerConnectionInfo connection, String channel, MessageInfo info) {
        if (connection == null || info == null || info.getType() == null ||
                channel == null || channel.isEmpty() ||
                info.isStatusMessage() || info.getBatch() != null) return;
        MessageInfo.MessageType type = info.getType();
        boolean content = type == MessageInfo.MessageType.NORMAL ||
                type == MessageInfo.MessageType.NOTICE ||
                type == MessageInfo.MessageType.ME;
        String event;
        if (content) event = "message";
        else if (type == MessageInfo.MessageType.JOIN) event = "join";
        else if (type == MessageInfo.MessageType.PART) event = "part";
        else if (type == MessageInfo.MessageType.QUIT) event = "quit";
        else if (type == MessageInfo.MessageType.NICK_CHANGE &&
                info instanceof NickChangeMessageInfo) event = "nick";
        else if (type == MessageInfo.MessageType.KICK &&
                info instanceof KickMessageInfo) event = "kick";
        else if (type == MessageInfo.MessageType.TOPIC) event = "topic";
        else if (type == MessageInfo.MessageType.MODE &&
                info instanceof ChannelModeMessageInfo) {
            // Emit each observed channel mode once for mode subscribers. Keep the legacy
            // ban event for existing scripts; a script should subscribe to one or the other.
            MessageSenderInfo modeSender = info.getSender();
            if (modeSender == null || modeSender.getNick() == null) return;
            long modeTime = info.getDate() == null ? System.currentTimeMillis()/1000 :
                    info.getDate().getTime()/1000;
            String modeServer = connection.getUUID().toString();
            if (channel.length() > 64 || modeSender.getNick().length() > 64 ||
                    channel.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96 ||
                    modeSender.getNick().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96) return;
            boolean observeModes = !eventRecipients(modeServer, "mode", null).isEmpty();
            String[] modeIdentity = observeModes ? captureSender(connection, channel, modeSender) : null;
            for (ChannelModeMessageInfo.Entry entry :
                    ((ChannelModeMessageInfo) info).getEntries()) {
                if (observeModes) {
                    String param = entry.getParam() == null ? "" : entry.getParam();
                    // Never export channel passwords or exact-unset values (possibly secrets).
                    boolean redacted = entry.getMode() == 'k' || entry.getType() == ChannelModeMessageInfo.EntryType.VALUE_EXACT_UNSET;
                    if (redacted) param = "";
                    if (param.length() <= 1024 && param.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 2048)
                        enqueueWithData("mode", modeServer, channel, modeSender.getNick(), param,
                                (entry.isRemoved() ? "-" : "+") + entry.getMode() + ":" +
                                        (redacted ? "redacted" : entry.getType().name()), modeTime,
                                null, null, null, modeIdentity, null);
                }
                if (entry.getMode() != 'b' || entry.isRemoved() ||
                        entry.getParam() == null || entry.getParam().isEmpty()) continue;
                String mask = entry.getParam();
                if (mask.length() > 1024 ||
                        mask.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2048)
                    continue;
                enqueue("ban", connection.getUUID().toString(), channel,
                        modeSender.getNick(), mask, "", modeTime);

            }
            return;
        }
        else return;

        MessageSenderInfo sender = info.getSender();
        if (sender == null || sender.getNick() == null) return;
        if (content) {
            if (info.getMessage() == null) return;
            // Avoid echo/reply loops; presence events are still observable.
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
        if (channel.length() > 64 || sender.getNick().length() > 64 ||
                value.length() > 1024 ||
                channel.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96 ||
                sender.getNick().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96 ||
                value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2048) return;
        // For kick, message_type carries the kicked target; nick is the actor.
        String messageType = "kick".equals(event) ?
                ((KickMessageInfo) info).getKickedNick() :
                content ? type.name().toLowerCase(java.util.Locale.ROOT) : "";
        if (messageType == null || messageType.length() > 64 ||
                messageType.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96)
            return;
        long timestamp = info.getDate() == null ?
                System.currentTimeMillis()/1000 : info.getDate().getTime()/1000;
        String server = connection.getUUID().toString();
        // No roster/DB lookup: preserve the observed sender before queuing.
        String[] observed = null;
        Object senderMembership = null;
        if (running && !console.isPaused(server)) {
            for (LuaScriptStore.Script script : eventRecipients(server, event, null)) {
                if ((remote!=null||queuedAutoMod(script)) && script.allowUserInfo &&
                        subscriptions.mayUseIdentityV2(script.id, server)) {
                    observed = captureSender(connection, channel, sender);
                    break;
                }
            }
        }
        // Capture the actual endpoint/mapping with the immutable live message.
        // Never reconstruct scope from a later connection or historical replay.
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
                timestamp, null, null, null, observed, null, "", senderMembership);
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

    /**
     * Explicit local /lua invocation. Never forwards the command to the IRC
     * server; only enabled scripts on this connection receive the text.
     * False means the UI should retain the command for retry.
     */
    public boolean onCommand(ServerConnectionInfo connection, String channel, String command) {
        if (connection == null || command == null || command.isEmpty())
            return false;
        if (!connection.isConnected() || connection.getApiInstance() == null)
            return false;
        String target = channel == null ? "" : channel;
        String nick = connection.getUserNick();
        if (nick == null) nick = "";
        if (target.length() > 64 || nick.length() > 64 || command.length() > 1024 ||
                target.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96 ||
                nick.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96 ||
                command.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2048 ||
                command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0 ||
                command.indexOf('\0') >= 0)
            return false;
        String builtin = command.trim().toLowerCase(Locale.ROOT);
        String server = connection.getUUID().toString();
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
        return enqueue("command", server, target, nick,
                command, "", System.currentTimeMillis() / 1000);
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
            // Local diagnostics must not affect IRC.
        }
    }

    private void autoTransportFailed(ServerConnectionInfo connection,LuaScriptStore.Script script,
                                     Pending request,String action) {
        metrics.inc(LuaEngineMetrics.Count.AUTO_TRANSPORT_FAILED);
        String line="[Lua: "+script.name+"] "+request.channel+" - "+request.nick+
                " - "+action+": scrittura IRC fallita";
        store.recordLog(script.id,line);
        main.post(() -> {
            if(!recordAutoModFailure(connection,request,action,"scrittura IRC fallita"))
                emitConsole(connection,line);
        });
    }

    /** Main thread: correlate failure only to the same decision. */
    private boolean recordAutoModFailure(ServerConnectionInfo connection,Pending request,String operation,String reason) {
        try {
            LuaAutoModReport.Notice notice=request.ambiguousAutoModNotice?null:request.autoModNotice;
            if(notice==null||connection==null||!(connection.getApiInstance() instanceof ServerConnectionApi))return false;
            return notice.recordFailure(request.channel,request.nick,operation,reason)&&
                    ((ServerConnectionApi)connection.getApiInstance()).getServerConnectionData()
                            .getServerStatusData().notifyMessageChanged(notice);
        } catch(RuntimeException ignored) {return false;}
    }

    /** Queue a command on the IRC transport; report success only from its write callback. */
    private void submitModerationCommand(ServerConnectionInfo connection,IRCConnection api,
                                         LuaScriptStore.Script script,Pending request,String verb,
                                         boolean trailing,String[] args,String channel,String action,
                                         String nick,String detail) {
        boolean automatic=automaticEffect(script,request);
        api.sendCommand(verb,trailing,args,ignored -> {
            if(automatic)metrics.inc(LuaEngineMetrics.Count.AUTO_TRANSPORT_WRITTEN);
            logModerationSent(connection,script,request,channel,action,nick,detail);
        },ignored -> {
            if(automatic)autoTransportFailed(connection,script,request,action);
            else main.post(() -> emitConsole(connection,"[Lua: "+script.name+"] "+action+": scrittura IRC fallita"));
        });
        moderationPacer.dispatched(request.server,SystemClock.elapsedRealtime());
        if(automatic)metrics.inc(LuaEngineMetrics.Count.AUTO_TRANSPORT_REQUESTED);
    }

    /** Local server-tab audit: the socket write succeeded, not confirmed by IRC. */
    private void logModerationSent(ServerConnectionInfo connection,
                                   LuaScriptStore.Script script, Pending request, String channel,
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

    private void showBuiltinCommand(ServerConnectionInfo connection, String builtin) {
        String server = connection.getUUID().toString();
        List<String> lines = new ArrayList<>();
        if ("help".equals(builtin)) {
            lines.add("[Lua] /lua help - guida generale");
            lines.add("[Lua] /lua list - script attivi sulla rete");
            lines.add("[Lua] /lua status - motore, script, errori e coda");
            lines.add("[Lua] /lua perf - contatori e latenze del motore globale");
            lines.add("[Lua] /lua stop | start - sospende o riprende sulla rete");
            lines.add("[Lua] /lua restart - reinizializza gli script di questa rete");
            lines.add("[Lua] /lua log - ultimi messaggi degli script sulla rete");
            lines.add("[Lua] /lua mask help | mod help - guida degli script");
        } else if ("list".equals(builtin)) {
            List<LuaScriptStore.Script> scripts = store.enabledOn(server);
            lines.add("[Lua] " + connection.getName() + " - script abilitati: " +
                    scripts.size() + (console.isRestarting(server) ?
                            " (riavvio in corso)" :
                            console.isPaused(server) ? " (sospesi)" : ""));
            for (LuaScriptStore.Script script : scripts)
                lines.add("[Lua] " + script.name);
        } else if ("log".equals(builtin)) {
            List<LuaConsoleState.LogLine> history = console.logs(server);
            lines.add("[Lua] " + connection.getName() + " - ultimi log: " + history.size());
            if (history.isEmpty()) lines.add("[Lua] Nessun log disponibile");
            for (LuaConsoleState.LogLine line : history)
                lines.add("[Lua] " + line.script + ": " + line.message);
        } else if ("perf".equals(builtin)) {
            for (String line : metrics.lines()) lines.add("[Lua] " + line);
            lines.add("[Lua] " + metrics.outageLine(SystemClock.elapsedRealtime()));
            lines.add("[Lua] Coda ingresso totale: " + queuedEvents.get()
                    + "; ordinaria: " + ordinaryIngress.get() + "/" + MAX_PENDING_EVENTS
                    + "; slot ordinari: " + dispatchSlots.ordinarySize() + "/" + MAX_PENDING_EVENTS);
            lines.add("[Lua] AutoMod coda ingresso: " + autoModIngress.get()
                    + "; picco " + autoModIngressPeak.get() + "; consegne in attesa/attive: "
                    + dispatchSlots.autoModSize() + "; picco " + dispatchSlots.autoModPeak());
            lines.add("[Lua] Harvester coda ingresso: "+harvesterIngress.get()
                    +"; picco "+harvesterIngressPeak.get()+"; consegne in attesa/attive: "
                    +dispatchSlots.harvesterSize()+"; picco "+dispatchSlots.harvesterPeak());
            lines.add("[Lua] AutoMod azioni in attesa: "+autoEffects.size()+"; picco "+autoEffects.peak()
                    +"; accodate "+metrics.count(LuaEngineMetrics.Count.AUTO_EFFECT_QUEUED)
                    +"; consegnate al trasporto "+metrics.count(LuaEngineMetrics.Count.AUTO_EFFECT_HANDLED)
                    +"; rifiutate "+metrics.count(LuaEngineMetrics.Count.AUTO_EFFECT_REJECTED)
                    +"; invalidate "+metrics.count(LuaEngineMetrics.Count.AUTO_EFFECT_INVALIDATED)
                    +"; attese anti-flood "+metrics.count(LuaEngineMetrics.Count.AUTO_EFFECT_WAIT));
            lines.add("[Lua] AutoMod trasporto (richieste, non conferme IRC): "
                    +metrics.count(LuaEngineMetrics.Count.AUTO_TRANSPORT_REQUESTED)
                    +"; scritture riuscite "+metrics.count(LuaEngineMetrics.Count.AUTO_TRANSPORT_WRITTEN)
                    +"; fallite "+metrics.count(LuaEngineMetrics.Count.AUTO_TRANSPORT_FAILED));
            lines.add("[Lua] AutoMod coda SQLite: " + inboxDepth.get()
                    + "; salvati " + metrics.count(LuaEngineMetrics.Count.INBOX_WRITTEN)
                    + "; completati " + metrics.count(LuaEngineMetrics.Count.INBOX_COMMITTED)
                    + "; recuperati " + metrics.count(LuaEngineMetrics.Count.INBOX_REPLAYED)
                    + "; invalidati " + metrics.count(LuaEngineMetrics.Count.INBOX_DISCARDED)
                    + "; residui da processi precedenti " + metrics.count(LuaEngineMetrics.Count.INBOX_ABANDONED)
                    + "; errori " + metrics.count(LuaEngineMetrics.Count.INBOX_FAILURE));
            io.post(() -> {
                try {
                    long identities=IdentityArchive.diskBytes(context);
                    long moderation=store.autoModDiskBytes();
                    long queue=SQLiteCompactionPolicy.diskBytes(new File(inbox.getDatabaseName()));
                    Runtime runtime=Runtime.getRuntime();
                    long heap=runtime.totalMemory()-runtime.freeMemory();
                    long pss=Debug.getPss();
                    String disk="[Lua] SQLite su disco (byte, inclusi WAL/SHM/journal): identita "
                            +identities+"; AutoMod "+moderation+"; inbox "+queue
                            +"; totale "+(identities+moderation+queue);
                    String memory="[Lua] Processo principale: heap Java usato "+heap
                            +" byte; PSS "+(pss>0?pss+" KiB":"n/d")
                            +" (non include il processo Lua isolato)";
                    String spool="[Lua] Inbox: "+inboxDepth.get()+" righe; "
                            +inboxMembership.size()+" riferimenti di presenza condivisi";
                    main.post(() -> {
                        emitConsole(connection,disk);
                        emitConsole(connection,memory);
                        emitConsole(connection,spool);
                    });
                } catch(RuntimeException failure) {
                    main.post(() -> emitConsole(connection,"[Lua] Misure SQLite/RAM non disponibili"));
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
        for (String line : lines) emitConsole(connection, line);
    }

    private void showNetworkStatus(ServerConnectionInfo connection, int queued) {
        String server = connection.getUUID().toString();
        List<LuaScriptStore.Script> installed = store.list();
        List<LuaScriptStore.Script> active = store.enabledOn(server);
        boolean paused = console.isPaused(server);
        emitConsole(connection, "[Lua] Stato - " + connection.getName() + ": " +
                (console.isRestarting(server) ? "RIAVVIO IN CORSO" :
                        paused ? "SOSPESO" :
                        remote == null ? "MOTORE NON DISPONIBILE" : "ATTIVO"));
        emitConsole(connection, "[Lua] Script sulla rete: " + active.size() +
                "; moderazioni in coda: " + queued);
        for (LuaScriptStore.Script script : installed) {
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
        List<LuaScriptStore.Script> scripts = store.enabledOn(server);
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
            for (LuaScriptStore.Script script : scripts) {
                if (!console.isPaused(server) || console.generation(server) != generation)
                    return;
                try {
                    Message load = Message.obtain(null, LuaDiagnosticService.REQUEST_LOAD);
                    Bundle data = new Bundle();
                    data.putString(LuaDiagnosticService.EXTRA_SCRIPT_ID, script.id);
                    data.putString(LuaDiagnosticService.EXTRA_SERVER, server);
                    data.putByteArray(LuaDiagnosticService.EXTRA_SOURCE, store.sourceBytes(script));
                    load.setData(data);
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

    /** Consented observation of identity changes, only in locally shared public channels. */
    public void onIdentityObservation(ServerConnectionInfo connection, ServerConnectionData data,
            String event, String nick, IrcIdentityCache.Identity identity) {
        if (!("account".equals(event) || "chghost".equals(event)) ||
                !LuaIdentityQuery.valid(nick, 95) || nick.length() > 64) return;
        String server = connection.getUUID().toString();
        if (remote == null || console.isPaused(server) || eventRecipients(server, event, null).isEmpty()) return;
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
                    null, null, null, sender, null);
        }
    }

    public void onConnectionChanged(ServerConnectionInfo connection, boolean connected) {
        if (connection == null) return;
        if (!connected) {
            String serverId = connection.getUUID().toString();
            io.post(() -> clearModerationQueues(serverId));
        }
        enqueue(connected ? "connected" : "disconnected",
                connection.getUUID().toString(), "", "", "", "",
                System.currentTimeMillis() / 1000);
        if (connected) main.post(this::recoverMissingSandbox);
    }

    private boolean enqueue(String event, String server, String channel,
                            String nick, String text, String messageType, long time) {
        return enqueueOnly(event, server, channel, nick, text, messageType, time, null);
    }

    /** Optional single-script delivery for asynchronous history results. */
    private boolean enqueueOnly(String event, String server, String channel,
                                String nick, String text, String messageType, long time,
                                String onlyScriptId) {
        return enqueueOnlyWithIdentity(event, server, channel, nick, text, messageType,
                time, onlyScriptId, null, null);
    }

    private List<LuaScriptStore.Script> eventRecipients(String server, String event,
                                                        String onlyScriptId) {
        List<LuaScriptStore.Script> result = new ArrayList<>();
        for (LuaScriptStore.Script script : store.enabledOn(server)) {
            if (onlyScriptId != null && !onlyScriptId.equals(script.id)) continue;
            if (("account".equals(event) || "chghost".equals(event)) && !script.allowUserInfo) continue;
            if ("journal_status".equals(event) && !script.allowStorage) continue;
            if (subscriptions.accepts(script.id, server, event)) result.add(script);
        }
        return result;
    }

    /** Sender fields from the actual stored chat message, not a guessed current identity. */
    private boolean enqueueOnlyWithIdentity(String event, String server, String channel,
            String nick, String text, String messageType, long time, String onlyScriptId,
            String historyIdent, String historyHost) {
        return enqueueWithData(event, server, channel, nick, text, messageType, time,
                onlyScriptId, historyIdent, historyHost, null, null);
    }

    private boolean enqueueWithData(String event, String server, String channel, String nick,
            String text, String messageType, long time, String onlyScriptId,
            String historyIdent, String historyHost, String[] sender,
            LuaIdentityQuery query) {
        return enqueueWithData(event, server, channel, nick, text, messageType, time,
                onlyScriptId, historyIdent, historyHost, sender, query, "");
    }

    private static boolean queuedAutoMod(LuaScriptStore.Script script) {
        return LuaModerationPolicy.v4Script(script) && script.allowStorage;
    }

    /** Scheduling only: never grants data, journal or IRC privileges. */
    static boolean queuedHarvester(LuaScriptStore.Script script) {
        return script!=null&&"harvester.lua".equals(script.name)&&script.allowStorage;
    }

    private static boolean ordinaryQueue(LuaScriptStore.Script script) {
        return !queuedAutoMod(script)&&!queuedHarvester(script);
    }

    private void inboxError(Throwable failure) {
        metrics.inc(LuaEngineMetrics.Count.INBOX_FAILURE);
        android.util.Log.e("TIARCA-Lua","AutoMod inbox unavailable",failure);
    }

    /** Idle worker maintenance, never a condition for accepting a message. */
    private void maintainAutoModDatabases() {
        if(!running||inboxDepth.get()!=0||autoModIngress.get()!=0||harvesterIngress.get()!=0)return;
        store.compactAutoModFreedPages();
        if(inboxDepth.get()==0&&autoModIngress.get()==0&&harvesterIngress.get()==0)
            inbox.compactFreedPages();
    }

    private void initializeInbox() {
        if(inboxInitialized)return;
        try {
            int abandoned=inbox.beginSession(observationSession);
            metrics.add(LuaEngineMetrics.Count.INBOX_ABANDONED,abandoned);
            inboxDepth.set(inbox.count());
            inboxInitialized=true;
            store.purgeOldAutoModInboxAcks(observationSession);
        } catch(RuntimeException failure) {inboxError(failure);}
    }

    private int currentInboxPolicy(String id) {
        synchronized(store) {
            return inboxPolicies.current(id,store.find(id));
        }
    }

    private int captureInboxPolicy(LuaScriptStore.Script snapshot) {
        synchronized(store) {
            LuaScriptStore.Script current=store.find(snapshot.id);
            int epoch=inboxPolicies.current(snapshot.id,current);
            return LuaScriptPolicyEpochs.same(snapshot,current)?epoch:-1;
        }
    }

    private void refreshInboxPolicies() {
        // Refresh synchronously before resetting the VM, so delayed effects
        // cannot use consent captured before the script changed.
        java.util.Set<String> ids=inboxPolicies.ids();
        for(String id:ids)currentInboxPolicy(id);
        io.post(() -> {
            initializeInbox();
            if(!inboxInitialized)return;
            try {
                for(String id:ids) {
                    int removed=inbox.invalidateScriptPolicy(id,currentInboxPolicy(id));
                    metrics.add(LuaEngineMetrics.Count.INBOX_DISCARDED,removed);
                }
                inboxDepth.set(inbox.count());
            } catch(RuntimeException failure) {inboxError(failure);}
        });
    }

    private void invalidateInboxPolicy() {
        inboxPolicies.clear();
        io.post(() -> {
            initializeInbox();
            if(!inboxInitialized)return;
            try {
                metrics.add(LuaEngineMetrics.Count.INBOX_DISCARDED,inbox.clearRows());
                inboxDepth.set(inbox.count());
            } catch(RuntimeException failure) {inboxError(failure);}
        });
    }

    private void invalidateInboxNetwork(String server) {
        initializeInbox();
        if(!inboxInitialized)return;
        long generation=console.generation(server);
        try {
            int removed=inbox.invalidateNetwork(server,generation);
            metrics.add(LuaEngineMetrics.Count.INBOX_DISCARDED,removed);
            inboxDepth.set(inbox.count());
        } catch(RuntimeException failure) {inboxError(failure);}
    }

    private void persistInbox(List<LuaScriptStore.Script> recipients,String server,String channel,
                              String nick,String text,String source,long at,long generation,Map<String,Integer> policies,
                              String[] sender,Object membership,long receivedNanos,long receivedAt) {
        initializeInbox();
        String anchor=null;
        long membershipId=inboxMembership.id(membership);
        for(LuaScriptStore.Script snapshot:recipients) {
            LuaScriptStore.Script script=store.find(snapshot.id);
            int policy=policies.getOrDefault(snapshot.id,-1);
            if(!running||console.isPaused(server)||console.generation(server)!=generation||
                    policy<0||policy!=currentInboxPolicy(snapshot.id)||script==null||!script.isEnabledOn(server)||
                    !queuedAutoMod(script)||!script.allowUserInfo||!snapshot.sha256.equals(script.sha256)) {
                metrics.inc(LuaEngineMetrics.Count.INBOX_DISCARDED);
                continue;
            }
            if(!inboxInitialized) {
                metrics.inc(LuaEngineMetrics.Count.INBOX_FAILURE);
                continue;
            }
            try {
                if(anchor==null)anchor=archiveIdentity.anchor(context,sender,nick,receivedAt,at);
                long row=inbox.add(observationSession,script.id,script.sha256,server,channel,nick,
                        text,source,at,generation,policy,sender,anchor,membershipId,receivedNanos);
                inboxDepth.incrementAndGet();
                metrics.inc(LuaEngineMetrics.Count.INBOX_WRITTEN);
                drainInbox(script.id,row,false);
            } catch(RuntimeException failure) {inboxError(failure);}
        }
    }

    /** Only confirmed VM loads can consume the spool. Before that, the unknown
     * subscription mask must not turn a native message into a legacy event. */
    private void readyInbox(String scriptId,int epoch) {
        if(remote==null||epoch!=identityEpoch.get())return;
        LuaScriptStore.Script script=store.find(scriptId);
        if(!queuedAutoMod(script)||!script.allowUserInfo)return;
        if(Integer.valueOf(epoch).equals(inboxReady.get(scriptId)))return;
        initializeInbox();
        if(!inboxInitialized) {
            io.postDelayed(()->readyInbox(scriptId,epoch),1000L);return;
        }
        try {
            long last=inbox.last(scriptId);
            inboxScheduled.put(scriptId,0L);
            inboxTails.remove(scriptId);
            inboxReady.put(scriptId,epoch);
            drainInbox(scriptId,last,true);
        } catch(RuntimeException failure) {
            inboxError(failure);
            inboxReady.remove(scriptId,epoch);
            io.postDelayed(()->readyInbox(scriptId,epoch),1000L);
        }
    }

    private void sealInbox(String scriptId) {inboxTails.remove(scriptId);}

    /** One slot per consecutive disk range, not per message. A command or
     * timer inserted between ranges cannot overtake the earlier messages. */
    private void drainInbox(String scriptId,long through,boolean recovered) {
        if(!inboxInitialized||remote==null||
                !Integer.valueOf(identityEpoch.get()).equals(inboxReady.get(scriptId)))return;
        int epoch=identityEpoch.get();
        long after=inboxScheduled.getOrDefault(scriptId,0L);
        if(through<=after)return;
        LuaInboxBatch tail=inboxTails.get(scriptId);
        if(tail!=null&&tail.epoch==epoch) {
            tail.through=through;
            inboxScheduled.put(scriptId,through);
            return;
        }
        LuaInboxBatch batch=new LuaInboxBatch(scriptId,epoch,after,through,recovered?through:0);
        // Reserve ordering before reading any row. This placeholder has no
        // network and will be replaced by a fresh row ticket when activated.
        LuaDispatchSlots.Ticket slot=dispatchSlots.reserve(scriptId,"",true,true);
        slot.inboxBatch=batch;slot.inboxEpoch=epoch;
        inboxTails.put(scriptId,batch);
        inboxScheduled.put(scriptId,through);
        Runnable ready=dispatchSlots.submit(slot,()->startInboxBatch(slot));
        if(ready!=null)ready.run();
    }

    private boolean currentInboxBatch(LuaDispatchSlots.Ticket slot) {
        return slot.inboxBatch!=null&&dispatchSlots.valid(slot)&&remote!=null&&
                slot.inboxEpoch==identityEpoch.get()&&!slot.preserveInbox;
    }

    private void startInboxBatch(LuaDispatchSlots.Ticket slot) {
        if(!currentInboxBatch(slot)){finishSlot(slot);return;}
        LuaInboxBatch batch=slot.inboxBatch;
        try {
            LuaAutoModInbox.Ref ref=inbox.next(batch.script,batch.after);
            if(ref==null||!batch.contains(ref.id)) {
                if(inboxTails.get(batch.script)==batch)inboxTails.remove(batch.script);
                slot.inboxBatch=null;finishSlot(slot);return;
            }
            LuaDispatchSlots.Ticket next=dispatchSlots.continueInbox(slot,ref.server);
            if(next==null){finishSlot(slot);return;}
            next.inboxBatch=batch;next.inboxEpoch=batch.epoch;
            dispatchBatchRow(batch,next,ref);
        } catch(RuntimeException failure) {
            inboxError(failure);
            io.postDelayed(()->startInboxBatch(slot),1000L);
        }
    }

    private void dispatchBatchRow(LuaInboxBatch batch,LuaDispatchSlots.Ticket slot,LuaAutoModInbox.Ref ref) {
        batch.after=ref.id;
        slot.inboxId=ref.id;slot.inboxSource=ref.source;
        if(ref.id<=batch.recoveredThrough)metrics.inc(LuaEngineMetrics.Count.INBOX_REPLAYED);
        dispatchInboxMessage(ref,slot,batch.epoch);
    }

    /** Advance with a fresh ticket so a late reply cannot complete another row. */
    private boolean continueInboxBatch(LuaDispatchSlots.Ticket slot) {
        if(!currentInboxBatch(slot))return false;
        LuaInboxBatch batch=slot.inboxBatch;
        try {
            LuaAutoModInbox.Ref ref=inbox.next(batch.script,batch.after);
            if(ref==null||!batch.contains(ref.id)) {
                if(inboxTails.get(batch.script)==batch)inboxTails.remove(batch.script);
                return false;
            }
            LuaDispatchSlots.Ticket next=dispatchSlots.continueInbox(slot,ref.server);
            if(next==null)return false;
            next.inboxBatch=batch;next.inboxEpoch=batch.epoch;
            dispatchBatchRow(batch,next,ref);
            return true;
        } catch(RuntimeException failure) {
            inboxError(failure);
            io.postDelayed(()->finishSlot(slot),1000L);
            return true;
        }
    }

    private void dispatchInboxMessage(LuaAutoModInbox.Ref ref,LuaDispatchSlots.Ticket slot,int epoch) {
        if(!dispatchSlots.valid(slot)||remote==null||epoch!=identityEpoch.get()) {
            finishSlot(slot);return;
        }
        LuaAutoModInbox.Row row;
        try {
            if(store.autoModInboxAcked(ref.script,ref.source)) {
                if(removeInbox(ref.id,ref.script,ref.source,true))slot.inboxId=0;
                finishSlot(slot);return;
            }
            row=inbox.read(ref.id);
        } catch(IOException invalid) {
            // A structurally invalid row is terminal; do not loop forever.
            inboxError(invalid);finishSlot(slot);return;
        } catch(RuntimeException failure) {
            // Retry a transient read failure before dispatch; no callback has run.
            inboxError(failure);
            io.postDelayed(()->dispatchInboxMessage(ref,slot,epoch),1000L);
            return;
        }
        try {
            LuaScriptStore.Script script=store.find(ref.script);
            if(row==null||script==null||!script.isEnabledOn(ref.server)||!queuedAutoMod(script)||
                    !script.allowUserInfo||!script.sha256.equals(row.hash)||
                    !observationSession.equals(row.session)||row.policy!=currentInboxPolicy(row.script)||
                    !running||console.isPaused(row.server)||console.generation(row.server)!=row.generation||
                    !subscriptions.usesIdentityV2(row.script,row.server)||
                    !subscriptions.accepts(row.script,row.server,"message")) {
                finishSlot(slot);return;
            }
            LuaUserSnapshot users=new LuaUserSnapshot();
            try {
                ServerConnectionInfo connection=ServerConnectionManager.getInstance(context)
                        .getConnection(UUID.fromString(row.server));
                if(connection!=null&&connection.isConnected()&&connection.getApiInstance() instanceof ServerConnectionApi) {
                    ServerConnectionData live=((ServerConnectionApi)connection.getApiInstance()).getServerConnectionData();
                    users=LuaIdentityQuery.mentions(live,row.channel,row.nick,row.text);
                }
            } catch(RuntimeException unavailable) {users=new LuaUserSnapshot();}
            LuaChannelSnapshot channels=LuaChannelSnapshot.empty();
            Bundle data=new Bundle();
            data.putString(LuaDiagnosticService.EXTRA_SCRIPT_ID,row.script);
            data.putString(LuaDiagnosticService.EXTRA_EVENT,"message");
            data.putString(LuaDiagnosticService.EXTRA_SERVER,row.server);
            data.putString(LuaDiagnosticService.EXTRA_CHANNEL,row.channel);
            data.putString(LuaDiagnosticService.EXTRA_NICK,row.nick);
            data.putString(LuaDiagnosticService.EXTRA_TEXT,row.text);
            data.putStringArray(LuaDiagnosticService.EXTRA_SENDER,Arrays.copyOf(row.sender,5));
            data.putString(LuaDiagnosticService.EXTRA_MESSAGE_TYPE,"normal");
            data.putLong(LuaDiagnosticService.EXTRA_TIME,row.at);
            data.putString(LuaDiagnosticService.EXTRA_SOURCE_ID,row.source);
            data.putStringArrayList(LuaDiagnosticService.EXTRA_CHANNEL_NAMES,channels.names);
            data.putIntArray(LuaDiagnosticService.EXTRA_CHANNEL_COUNTS,channels.counts);
            data.putBoolean(LuaDiagnosticService.EXTRA_CHANNELS_TRUNCATED,channels.truncated);
            data.putStringArrayList(LuaDiagnosticService.EXTRA_USER_FIELDS,users.fields);
            data.putStringArrayList(LuaDiagnosticService.EXTRA_ROSTER_REALNAMES,users.realnames);
            data.putBoolean(LuaDiagnosticService.EXTRA_USERS_TRUNCATED,users.truncated);
            data.putBoolean(LuaDiagnosticService.EXTRA_CAN_READ_USERS,true);
            Message message=Message.obtain(null,LuaDiagnosticService.REQUEST_EVENT);
            message.setData(data);
            Pending request=new Pending(row.script,row.server,row.channel,row.nick,"message",true,
                    row.generation,"",row.text,row.at);
            request.sourceId=row.source;request.senderMembership=inboxMembership.token(row.membership);
            request.archiveCapture=row.sender;request.archiveAnchor=row.anchor;
            request.slot=slot;request.epoch=epoch;request.autoPolicy=row.policy;
            request.receivedNanos=row.receivedNanos==0?System.nanoTime():row.receivedNanos;
            metrics.inc(LuaEngineMetrics.Count.PREPARED);
            dispatchPrepared(message,request);
        } catch(RuntimeException failure) {
            inboxError(failure);finishSlot(slot);
        }
    }

    private boolean removeInbox(long row,String script,String source,boolean committed) {
        try {
            if(inbox.remove(row)) {
                inboxDepth.decrementAndGet();
                metrics.inc(committed?LuaEngineMetrics.Count.INBOX_COMMITTED:LuaEngineMetrics.Count.INBOX_DISCARDED);
            }
            // Delete the receipt only after the spool row is gone. If this
            // operation fails the receipt still prevents duplicate processing.
            if(committed)store.forgetAutoModInboxAck(script,source);
            return true;
        } catch(RuntimeException failure) {inboxError(failure);return false;}
    }

    private void preserveInboxOnIpcFailure(Pending request,Messenger destination) {
        if(request.slot.inboxId==0)return;
        request.slot.preserveInbox=true;
        main.post(() -> {
            if(destination!=null&&remote==destination)onSandboxLost();
        });
    }


    private boolean enqueueWithData(String event, String server, String channel, String nick,
            String text, String messageType, long time, String onlyScriptId,
            String historyIdent, String historyHost, String[] sender,
            LuaIdentityQuery query, String inheritedSourceId) {
        return enqueueWithData(event,server,channel,nick,text,messageType,time,onlyScriptId,
                historyIdent,historyHost,sender,query,inheritedSourceId,null);
    }

    private boolean enqueueWithData(String event, String server, String channel, String nick,
            String text, String messageType, long time, String onlyScriptId,
            String historyIdent, String historyHost, String[] sender,
            LuaIdentityQuery query, String inheritedSourceId,Object senderMembership) {
        final long receivedNanos = System.nanoTime();
        final long receivedAt=System.currentTimeMillis();
        metrics.inc(LuaEngineMetrics.Count.RECEIVED);
        boolean engineAbsent = remote == null;
        boolean paused = console.isPaused(server);
        if (paused || !running) {
            metrics.unavailable(false);
            return false;
        }
        List<LuaScriptStore.Script> recipients = eventRecipients(server, event, onlyScriptId);
        final String sourceId = !inheritedSourceId.isEmpty() ? inheritedSourceId :
                ("message".equals(event) || "own_message".equals(event)) ?
                    observationSession + ":" + observationSequence.incrementAndGet() : "";
        long currentGeneration = console.generation(server);
        int currentEpoch = identityEpoch.get();
        // Only genuine captured channel messages, not commands, history or synthetic callbacks.
        final java.util.Set<String> durableIds=new java.util.HashSet<>();
        final List<LuaScriptStore.Script> durable=new ArrayList<>();
        if("message".equals(event)&&"normal".equals(messageType)&&
                sender!=null&&sender.length==LuaArchiveIdentity.CAPTURE_FIELDS&&
                query==null&&LuaAutoModStats.scope(channel)) {
            for(LuaScriptStore.Script script:recipients) {
                if(queuedAutoMod(script)&&script.allowUserInfo&&
                        subscriptions.mayUseIdentityV2(script.id,server)) {
                    durable.add(script);durableIds.add(script.id);
                }
            }
        }
        boolean savedToWorker=false;
        if(!durable.isEmpty()) {
            final Map<String,Integer> policies=new HashMap<>();
            for(LuaScriptStore.Script script:durable)policies.put(script.id,captureInboxPolicy(script));
            savedToWorker=io.post(() -> persistInbox(durable,server,channel,nick,text,sourceId,
                    time,currentGeneration,policies,sender,senderMembership,receivedNanos,receivedAt));
            if(!savedToWorker)metrics.inc(LuaEngineMetrics.Count.POST_FAILED);
            else recipients.removeIf(s -> durableIds.contains(s.id));
        }
        final boolean durableAccepted=savedToWorker;
        final java.util.Set<String> notReady=new java.util.HashSet<>();
        if(!engineAbsent) {
            for(LuaScriptStore.Script script:recipients)
                if(queuedAutoMod(script)&&script.allowUserInfo&&
                        !Integer.valueOf(currentEpoch).equals(inboxReady.get(script.id)))notReady.add(script.id);
            // Keep a typed command available for retry instead of applying it
            // ahead of recovered messages while the VM is still loading.
            if("command".equals(event)&&!notReady.isEmpty()) {
                metrics.unavailable(false);
                return false;
            }
            recipients.removeIf(s -> notReady.contains(s.id));
        }
        if(engineAbsent) {
            if(!recipients.isEmpty()||!durableAccepted)metrics.unavailable(true);
            if(durableAccepted)metrics.inc(LuaEngineMetrics.Count.ENQUEUED);
            return durableAccepted;
        }
        if(recipients.isEmpty()) {
            if(durableAccepted)metrics.inc(LuaEngineMetrics.Count.ENQUEUED);
            else metrics.inc(LuaEngineMetrics.Count.FILTERED);
            return durableAccepted;
        }
        final boolean autoMod=recipients.stream().anyMatch(LuaScriptDispatcher::queuedAutoMod);
        final boolean harvester=recipients.stream().anyMatch(LuaScriptDispatcher::queuedHarvester);
        final boolean ordinary=recipients.stream().anyMatch(LuaScriptDispatcher::ordinaryQueue);
        // Keep the ordinary quota independent of both observation paths.
        // Deferred work retains raw fields until its per-script FIFO is active.
        boolean ordinaryAllowed = false;
        if (ordinary) {
            if (ordinaryIngress.incrementAndGet() <= MAX_PENDING_EVENTS) ordinaryAllowed = true;
            else {
                ordinaryIngress.decrementAndGet();
                metrics.inc(LuaEngineMetrics.Count.INPUT_FULL);
            }
        }
        if (!autoMod && !harvester && !ordinaryAllowed) {
            if(durableAccepted)metrics.inc(LuaEngineMetrics.Count.ENQUEUED);
            return durableAccepted;
        }
        final boolean admitOrdinary = ordinaryAllowed;
        queuedEvents.incrementAndGet();
        if (autoMod) {
            int depth = autoModIngress.incrementAndGet();
            autoModIngressPeak.accumulateAndGet(depth, Math::max);
        }
        if(harvester)harvesterIngressPeak.accumulateAndGet(harvesterIngress.incrementAndGet(),Math::max);
        // Capture the recipients actually admitted at ingress. Do not start a
        // new script or disclose a queued observation under changed consent.
        final Map<String,LuaScriptStore.Script> admitted=new HashMap<>();
        for(LuaScriptStore.Script script:recipients)
            if(queuedAutoMod(script)?autoMod:queuedHarvester(script)?harvester:admitOrdinary)
                admitted.put(script.id,script);
        Runnable process = () -> {
            try {
                if (remote == null || console.isPaused(server) ||
                        console.generation(server) != currentGeneration ||
                        identityEpoch.get() != currentEpoch) {
                    metrics.inc(LuaEngineMetrics.Count.STALE_INPUT);
                    return;
                }
                List<LuaScriptStore.Script> eligible =
                        eventRecipients(server, event, onlyScriptId);
                eligible.removeIf(s -> !LuaScriptPolicyEpochs.same(admitted.get(s.id),s)
                        ||(durableAccepted&&durableIds.contains(s.id))||notReady.contains(s.id));
                if (eligible.isEmpty()) {
                    metrics.inc(LuaEngineMetrics.Count.STALE_INPUT);
                    return;
                }

                // Shared preparation for ordinary recipients only. Deferred
                // work owns no roster or Binder payload until its turn.
                class Preparation {
                    ServerConnectionData connectionData;
                    boolean connectionChecked;
                    LuaChannelSnapshot sharedChannels;
                    LuaUserSnapshot roster;
                    void prepare(LuaScriptStore.Script script, LuaDispatchSlots.Ticket slot,
                                 boolean alreadySubmitted) {
                    if (!dispatchSlots.valid(slot) || remote == null || console.isPaused(server) ||
                            identityEpoch.get() != currentEpoch ||
                            console.generation(server) != currentGeneration) {
                        metrics.inc(LuaEngineMetrics.Count.DISPATCH_REJECTED);
                        finishSlot(slot);
                        return;
                    }
                    LuaScriptStore.Script current = store.find(script.id);
                    if (current == null || !current.isEnabledOn(server) ||
                            current.allowStorage != slot.serial ||
                            !subscriptions.accepts(current.id, server, event) ||
                            (alreadySubmitted && (!LuaScriptPolicyEpochs.same(script,current)||
                                    (slot.autoMod?!queuedAutoMod(current):!queuedHarvester(current)))) ||
                            (query != null && (!subscriptions.usesIdentityV2(current.id, server) ||
                             (!"c".equals(query.kind) && !current.allowUserInfo)))) {
                        metrics.inc(LuaEngineMetrics.Count.DISPATCH_REJECTED);
                        finishSlot(slot);
                        return;
                    }
                    script = current;
                    try {
                    metrics.inc(LuaEngineMetrics.Count.PREPARED);
                    boolean legacy = !subscriptions.usesIdentityV2(script.id, server);
                    // V4 needs only exact tokens observed in this message's channel.
                    boolean mentions = !legacy && script.allowUserInfo &&
                            LuaModerationPolicy.v4Script(script) && "message".equals(event) &&
                            "normal".equals(messageType);
                    if ((legacy || query != null || mentions) && !connectionChecked) {
                        connectionChecked = true;
                        if (!"disconnected".equals(event)) {
                            try {
                                ServerConnectionInfo conn = ServerConnectionManager.getInstance(context)
                                        .getConnection(UUID.fromString(server));
                                if (conn != null && conn.isConnected() &&
                                        conn.getApiInstance() instanceof ServerConnectionApi)
                                    connectionData = ((ServerConnectionApi) conn.getApiInstance())
                                            .getServerConnectionData();
                            } catch (RuntimeException ignored) { }
                        }
                    }
                    LuaChannelSnapshot channels = LuaChannelSnapshot.empty();
                    LuaUserSnapshot users = new LuaUserSnapshot();
                    String deliveredText = text;
                    ArrayList<String> channelState = null;
                    if (query != null) {
                        metrics.inc(LuaEngineMetrics.Count.IDENTITY_QUERY);
                        LuaIdentityQuery.Result result = query.execute(connectionData);
                        channels = result.channels;
                        users = result.users;
                        deliveredText = result.metadata(query.kind);
                        channelState = result.channelState;
                        // A reload/stop during the lookup must not deliver data to a new VM.
                        if (identityEpoch.get() != currentEpoch ||
                                console.generation(server) != currentGeneration ||
                                console.isPaused(server)) {
                            metrics.inc(LuaEngineMetrics.Count.DISPATCH_REJECTED);
                            finishSlot(slot);
                            return;
                        }
                    } else if (legacy) {
                        if (sharedChannels == null) {
                            try {
                                sharedChannels = LuaChannelSnapshot.capture(connectionData);
                            } catch (RuntimeException ignored) {
                                sharedChannels = LuaChannelSnapshot.empty();
                            }
                        }
                        channels = sharedChannels;
                        if (script.allowUserInfo && connectionData != null) {
                            if (roster == null) {
                                metrics.inc(LuaEngineMetrics.Count.ROSTER_CAPTURE);
                                try {
                                    roster = LuaUserSnapshot.capture(connectionData, channel, nick);
                                } catch (RuntimeException ignored) {
                                    roster = new LuaUserSnapshot();
                                }
                            }
                            users = roster;
                        }
                    } else if (mentions && connectionData != null) {
                        try {
                            users = LuaIdentityQuery.mentions(connectionData, channel, nick, text);
                        } catch (RuntimeException unavailable) {
                            users = new LuaUserSnapshot();
                        }
                    }
                    Message request = Message.obtain(null, LuaDiagnosticService.REQUEST_EVENT);
                    Bundle data = new Bundle();
                    data.putString(LuaDiagnosticService.EXTRA_SCRIPT_ID, script.id);
                    data.putString(LuaDiagnosticService.EXTRA_EVENT, event);
                    data.putString(LuaDiagnosticService.EXTRA_SERVER, server);
                    data.putString(LuaDiagnosticService.EXTRA_CHANNEL, channel);
                    data.putString(LuaDiagnosticService.EXTRA_NICK, nick);
                    data.putString(LuaDiagnosticService.EXTRA_TEXT, deliveredText);
                    if (sender != null && script.allowUserInfo &&
                            subscriptions.mayUseIdentityV2(script.id, server)) {
                        String[] delivery = sender.length == LuaArchiveIdentity.CAPTURE_FIELDS ?
                                Arrays.copyOf(sender, 5) : sender;
                        data.putStringArray(LuaDiagnosticService.EXTRA_SENDER, delivery);
                    }
                    data.putString(LuaDiagnosticService.EXTRA_MESSAGE_TYPE, messageType);
                    if ("history".equals(event)) {
                        data.putString(LuaDiagnosticService.EXTRA_HISTORY_IDENT,
                                historyIdent == null ? "" : historyIdent);
                        data.putString(LuaDiagnosticService.EXTRA_HISTORY_HOST,
                                historyHost == null ? "" : historyHost);
                    }
                    // Identity pages are observations delivered now; a continuation
                    // must not carry the original command's stale activity time.
                    long deliveredTime=query==null?time:System.currentTimeMillis()/1000L;
                    data.putLong(LuaDiagnosticService.EXTRA_TIME, deliveredTime);
                    data.putString(LuaDiagnosticService.EXTRA_SOURCE_ID, sourceId);
                    data.putStringArrayList(LuaDiagnosticService.EXTRA_CHANNEL_NAMES,
                            channels.names);
                    data.putIntArray(LuaDiagnosticService.EXTRA_CHANNEL_COUNTS, channels.counts);
                    data.putBoolean(LuaDiagnosticService.EXTRA_CHANNELS_TRUNCATED,
                            channels.truncated);
                    data.putStringArrayList(LuaDiagnosticService.EXTRA_USER_FIELDS,
                            users.fields);
                    data.putStringArrayList(LuaDiagnosticService.EXTRA_ROSTER_REALNAMES, users.realnames);
                    if (channelState != null) data.putStringArrayList(LuaDiagnosticService.EXTRA_CHANNEL_STATE, channelState);
                    data.putBoolean(LuaDiagnosticService.EXTRA_USERS_TRUNCATED,
                            users.truncated);
                    data.putBoolean(LuaDiagnosticService.EXTRA_CAN_READ_USERS,
                            script.allowUserInfo);
                    request.setData(data);
                    Pending identity = new Pending(script.id, server, channel, nick, event, true,
                            currentGeneration, "command".equals(event) ? text :
                                    "identity".equals(event) ? messageType : "",
                            "message".equals(event) || "identity".equals(event) ? deliveredText : "",
                            deliveredTime, query);
                    identity.sourceId = sourceId;
                    identity.senderMembership = senderMembership;
                    if (!legacy && script.allowUserInfo && LuaModerationPolicy.v4Script(script) &&
                            "message".equals(event) && "normal".equals(messageType) &&
                            sender != null && sender.length == LuaArchiveIdentity.CAPTURE_FIELDS)
                        identity.archiveCapture = sender;
                    identity.slot = slot;
                    identity.epoch = currentEpoch;
                    identity.receivedNanos = receivedNanos;
                    if (alreadySubmitted) dispatchPrepared(request, identity);
                    else {
                        Runnable ready = dispatchSlots.submit(slot, () -> dispatchPrepared(request, identity));
                        if (ready != null) ready.run();
                    }
                    } catch (RuntimeException failure) {
                        metrics.inc(LuaEngineMetrics.Count.DISPATCH_REJECTED);
                        android.util.Log.e("TIARCA-Lua", "Event preparation failed", failure);
                        finishSlot(slot);
                    }
                    }
                }
                Preparation shared = new Preparation();
                for (LuaScriptStore.Script script : eligible) {
                    boolean mod=queuedAutoMod(script),collector=queuedHarvester(script);
                    boolean deferred=mod||collector;
                    if(mod?!autoMod:collector?!harvester:!admitOrdinary)continue;
                    LuaDispatchSlots.Ticket slot=dispatchSlots.reserve(script.id,server,
                            script.allowStorage,mod,collector);
                    if (slot == null) {
                        metrics.inc(LuaEngineMetrics.Count.SLOT_FULL);
                        continue;
                    }
                    if (deferred) {
                        if(mod)sealInbox(script.id);
                        Runnable ready = dispatchSlots.submit(slot,
                                () -> new Preparation().prepare(script, slot, true));
                        if (ready != null) ready.run();
                    } else shared.prepare(script, slot, false);
                }
            } finally {
                queuedEvents.decrementAndGet();
                if (admitOrdinary) ordinaryIngress.decrementAndGet();
                if(autoMod)autoModIngress.decrementAndGet();
                if(harvester)harvesterIngress.decrementAndGet();
            }
        };
        boolean accepted=io.post(process);
        if (!accepted) {
            queuedEvents.decrementAndGet();
            if (admitOrdinary) ordinaryIngress.decrementAndGet();
            if(autoMod)autoModIngress.decrementAndGet();
            if(harvester)harvesterIngress.decrementAndGet();
            metrics.inc(LuaEngineMetrics.Count.POST_FAILED);
        }
        if(accepted||durableAccepted)metrics.inc(LuaEngineMetrics.Count.ENQUEUED);
        return accepted||durableAccepted;
    }

    private boolean currentEvent(Pending request) {
        return dispatchSlots.valid(request.slot) && request.epoch == identityEpoch.get() &&
                !console.isPaused(request.server) &&
                console.generation(request.server) == request.generation &&
                (request.autoPolicy<0||request.autoPolicy==currentInboxPolicy(request.scriptId));
    }

    private void finishSlot(LuaDispatchSlots.Ticket slot) {
        if (slot == null) return;
        io.post(() -> {
            if(slot.inboxId!=0&&!slot.preserveInbox&&dispatchSlots.valid(slot)&&
                    remote!=null&&slot.inboxEpoch==identityEpoch.get()) {
                // A terminal rejection is not replayed forever. An invalidated
                // sandbox slot, in contrast, leaves its row for the replacement.
                try {
                    boolean acked=store.autoModInboxAcked(slot.script,slot.inboxSource);
                    if(!removeInbox(slot.inboxId,slot.script,slot.inboxSource,acked)) {
                        io.postDelayed(()->finishSlot(slot),1000L);return;
                    }
                    slot.inboxId=0;
                } catch(RuntimeException failure) {
                    inboxError(failure);
                    io.postDelayed(()->finishSlot(slot),1000L);return;
                }
            }
            if(continueInboxBatch(slot))return;
            Runnable ready = dispatchSlots.finish(slot);
            if (ready != null && !slot.preserveInbox) ready.run();
        });
    }

    /** Serialized per storage-enabled script, even across different IRC networks. */
    private void dispatchPrepared(Message message, Pending request) {
        LuaScriptStore.Script script = store.find(request.scriptId);
        if (!currentEvent(request) || remote == null || script == null ||
                !script.isEnabledOn(request.server) ||
                script.allowStorage != request.slot.serial ||
                !subscriptions.accepts(script.id, request.server, request.event)) {
            metrics.inc(LuaEngineMetrics.Count.DISPATCH_REJECTED);
            finishSlot(request.slot);
            return;
        }
        Bundle data = message.getData();
        data.putBoolean(LuaDiagnosticService.EXTRA_CAN_STORE, script.allowStorage);
        // Permission revocation must never expose a previously prepared roster.
        if (!script.allowUserInfo) {
            data.putBoolean(LuaDiagnosticService.EXTRA_CAN_READ_USERS, false);
            data.putStringArrayList(LuaDiagnosticService.EXTRA_USER_FIELDS, new ArrayList<>());
            data.remove(LuaDiagnosticService.EXTRA_SENDER);
            data.remove(LuaDiagnosticService.EXTRA_ROSTER_REALNAMES);
            data.remove(LuaDiagnosticService.EXTRA_CHANNEL_STATE);
            data.remove(LuaDiagnosticService.EXTRA_HISTORY_IDENT);
            data.remove(LuaDiagnosticService.EXTRA_HISTORY_HOST);
        }
        try {
            if (!currentEvent(request)) {
                metrics.inc(LuaEngineMetrics.Count.DISPATCH_REJECTED);
                sentStorageVersions.remove(script.id);
                finishSlot(request.slot);
                return;
            }
            // Resolve at dispatch, after previous callbacks and storage commits,
            // not at enqueue. Missing native evidence never falls back to the old graph.
            String[] preparedSender = data.getStringArray(LuaDiagnosticService.EXTRA_SENDER);
            if (preparedSender != null && preparedSender.length == 5 && script.allowUserInfo &&
                    LuaModerationPolicy.v4Script(script) && "message".equals(request.event) &&
                    "normal".equals(data.getString(LuaDiagnosticService.EXTRA_MESSAGE_TYPE)) &&
                    subscriptions.usesIdentityV2(script.id, request.server)) {
                request.archiveWire = request.archiveAnchor!=null?
                        archiveIdentity.resolveQueued(context,request.archiveAnchor):
                        archiveIdentity.resolve(context,request.archiveCapture,request.nick,request.eventTimestamp);
                String[] delivery = Arrays.copyOf(preparedSender, 6);
                delivery[5] = request.archiveWire;
                data.putStringArray(LuaDiagnosticService.EXTRA_SENDER, delivery);
            }
            if (script.allowStorage) {
                LuaScriptStorage.Snapshot revision = store.storageRevision(script.id, request.server,
                        request.archiveWire, request.eventTimestamp, "timer".equals(request.event),
                        request.channel,
                        "command".equals(request.event)?request.commandText:null,
                        preparedSender!=null&&preparedSender.length>=5&&script.allowUserInfo?preparedSender[3]:null);
                request.storageVersion = revision.version;
                data.putLong(LuaDiagnosticService.EXTRA_STORAGE_VERSION, revision.version);
                if (!Long.valueOf(revision.version).equals(sentStorageVersions.get(script.id)))
                    data.putStringArrayList(LuaDiagnosticService.EXTRA_STORAGE_PAIRS, revision.pairs());
            } else {
                sentStorageVersions.remove(script.id);
                data.putStringArrayList(LuaDiagnosticService.EXTRA_STORAGE_PAIRS, new ArrayList<>());
            }
            // Only a verified AutoMod message can request a second, read-only
            // sample projection. Retain the exact delivered event, not a new IRC read.
            if(script.allowStorage&&script.allowUserInfo&&LuaModerationPolicy.v4Script(script)&&
                    request.archiveWire!=null&&"message".equals(request.event))
                request.sampleReplay=new Bundle(data);
            request.sentNanos = System.nanoTime();
            metrics.queue(request.sentNanos - request.receivedNanos);
            // Messenger may recycle the Message after send; inspect Bundle first.
            ArrayList<String> rows = data.getStringArrayList(LuaDiagnosticService.EXTRA_USER_FIELDS);
            int rowCount = rows == null ? 0 : rows.size() / LuaUserSnapshot.FIELDS;
            boolean fullStorage = script.allowStorage &&
                    data.containsKey(LuaDiagnosticService.EXTRA_STORAGE_PAIRS);
            Messenger destination=remote;
            if (!sendMessage(message, request)) {
                metrics.inc(LuaEngineMetrics.Count.IPC_FAILED);
                sentStorageVersions.remove(script.id);
                preserveInboxOnIpcFailure(request,destination);
                finishSlot(request.slot);
            } else {
                metrics.inc(LuaEngineMetrics.Count.IPC_SENT);
                metrics.add(LuaEngineMetrics.Count.ROSTER_ROWS, rowCount);
                if (fullStorage) metrics.inc(LuaEngineMetrics.Count.STORAGE_SNAPSHOT);
                if (script.allowStorage)
                    sentStorageVersions.put(script.id, request.storageVersion);
            }
        } catch (IOException failure) {
            metrics.inc(LuaEngineMetrics.Count.STORAGE_FAILURE);
            sentStorageVersions.remove(script.id);
            if (currentEvent(request)) {
                store.fail(script.id, "Lua persistent data unavailable");
                main.post(this::reload);
            }
            finishSlot(request.slot);
        }
    }

    private static String safeHistoricIdentity(String value, int limit) {
        return value != null && value.length() <= limit &&
                value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= limit &&
                value.indexOf('\n') < 0 && value.indexOf('\r') < 0 &&
                value.indexOf('\t') < 0 && value.indexOf('\0') < 0 ?
                value : "";
    }

    /** Read the bounded existing SQLite history only after an authorized Lua
     * callback explicitly requests it. No automatic collector queries. */
    private void lookupHistoryForScript(LuaScriptStore.Script script, Pending request,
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
            ServerConnectionInfo conn = ServerConnectionManager.getInstance(context)
                    .getConnection(UUID.fromString(server));
            if (conn == null || !(conn.getApiInstance() instanceof ServerConnectionApi)) {
                respond.accept(null, 0L);
                return;
            }
            ServerConnectionApi api = (ServerConnectionApi) conn.getApiInstance();
            // The event already scopes the channel; the target may have just been kicked.
            MessageFilterOptions filter = new MessageFilterOptions();
            filter.restrictToMessageTypes = Arrays.asList(
                    MessageInfo.MessageType.NORMAL, MessageInfo.MessageType.ME);
            if(!(api.getMessageStorageApi() instanceof io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi)) {
                respond.accept(null,0L);return;
            }
            io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi storage=
                    (io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi)api.getMessageStorageApi();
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
                        // Preserve the existing IPC text budget, without splitting
                        // a UTF-16 surrogate pair at the boundary.
                        int end=Math.min(512,text.length());
                        if(end<text.length()&&end>0&&Character.isHighSurrogate(text.charAt(end-1)))end--;
                        text=text.substring(0,end);
                        enqueueOnlyWithIdentity("history",server,channel,nick,text,token,
                                m.getDate().getTime()/1000,script.id,
                                safeHistoricIdentity(m.getSender().getUser(),96),
                                safeHistoricIdentity(m.getSender().getHost(),256));
                    },error->respond.accept(null,0L));
        } catch (RuntimeException ignored) {
            respond.accept(null, 0L);
        }
    }

    private boolean handleReply(Message message) {
        Bundle data = message.getData();
        int requestId = data.getInt(LuaDiagnosticService.EXTRA_REQUEST_ID);
        if (message.what == LuaDiagnosticService.RESPONSE_SCRIPT_STARTED) {
            Pending started = pending.get(requestId);
            if (remote != null && started != null && started.scriptId.equals(
                    data.getString(LuaDiagnosticService.EXTRA_SCRIPT_ID))) {
                crashTracker.started(requestId);
                sandboxIdentity = LuaSandboxExit.Identity.fromStarted(data);
            }
            return true;
        }
        if (message.what != LuaDiagnosticService.RESPONSE_SCRIPT) return true;
        Pending request = pending.remove(requestId);
        if (request == null) return true;
        crashTracker.completed(requestId, request.scriptId, request.isEvent);
        if (request.scriptId.equals(data.getString(LuaDiagnosticService.EXTRA_SCRIPT_ID)))
            metrics.memory(data.getLong(LuaDiagnosticService.EXTRA_LUA_BYTES, -1));
        if (request.isEvent) {
            metrics.inc(LuaEngineMetrics.Count.REPLIED);
            metrics.ipc(System.nanoTime() - request.sentNanos);
            metrics.nativeCall(data.getLong(LuaDiagnosticService.EXTRA_NATIVE_NANOS, -1));
            handleEventReply(request, data);
            return true;
        }
        String id = data.getString(LuaDiagnosticService.EXTRA_SCRIPT_ID);
        if (!request.scriptId.equals(id)) return true;
        String status = data.getString(LuaDiagnosticService.EXTRA_STATUS, "");
        if (!request.isEvent && "OK".equals(status)) {
            subscriptions.complete(id, "restart".equals(request.event) ? request.server : "",
                    requestId, data.getInt(LuaDiagnosticService.EXTRA_EVENT_MASK, -1));
            if(!"restart".equals(request.event))
                io.post(() -> readyInbox(id,request.epoch));
        }
        if ("restart".equals(request.event)) {
            LuaScriptStore.Script restartScript = store.find(id);
            ServerConnectionInfo conn = null;
            try {
                conn = ServerConnectionManager.getInstance(context)
                        .getConnection(UUID.fromString(request.server));
            } catch (RuntimeException ignored) { }
            if (conn != null)
                restartResult(conn, request.server, request.generation,
                        restartScript == null ? id : restartScript.name, status);
            return true;
        }
        LuaScriptStore.Script script = store.find(id);
        if (script != null && script.isEnabledOn(request.server) && !"OK".equals(status)) {
            console.log(request.server, script.name, status);
            store.fail(id, status);
            reload();
        }
        return true;
    }

    private void handleEventReply(Pending request, Bundle data) {
        String id = request.scriptId;
        LuaScriptStore.Script script = store.find(id);
        if (!currentEvent(request) || script == null || !script.isEnabledOn(request.server)) {
            metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
            finishSlot(request.slot);
            return;
        }
        String status = data.getString(LuaDiagnosticService.EXTRA_STATUS, "");
        ArrayList<String> actions = data.getStringArrayList(LuaDiagnosticService.EXTRA_ACTIONS);
        if (!id.equals(data.getString(LuaDiagnosticService.EXTRA_SCRIPT_ID)) ||
                !"OK".equals(status) || actions == null || actions.size() > LuaDiagnosticService.MAX_ACTIONS * 3 ||
                actions.size() % 3 != 0 || actions.contains(null)) {
            metrics.inc(LuaEngineMetrics.Count.CALLBACK_FAILED);
            store.fail(id, "OK".equals(status) ? "Lua returned invalid actions" : status);
            reload();
            finishSlot(request.slot);
            return;
        }
        if (request.archiveWire != null && !LuaArchiveIdentity.currentNative(context, request.archiveWire)) {
            metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
            finishSlot(request.slot);
            return;
        }
        // A classification callback has exactly one effect and no sanctions.
        // Hold the original serialized slot until the second callback commits.
        if(LuaModerationPolicy.v4Script(script)&&actions.size()==3&&
                "store".equals(actions.get(0))&&LuaAutoModSamples.REQUEST.equals(actions.get(1))) {
            if(request.sampleReplay==null||request.samplePrepared||!script.allowStorage||
                    !script.allowUserInfo||request.storageVersion<0) {
                store.fail(id,"Invalid AutoMod sample request");
                reload();finishSlot(request.slot);return;
            }
            request.samplePrepared=true;
            io.post(() -> replayAutoModSamples(request,actions.get(2)));
            return;
        }
        // A prepared event must complete its sample transaction even if there
        // is no sanction. Reject an incomplete reply before delivering effects.
        boolean mutates = false;
        boolean sampleDone=false;
        for (int i = 0; i < actions.size(); i += 3) {
            if ("store".equals(actions.get(i)) || "erase".equals(actions.get(i))) {
                mutates = true;
                if("store".equals(actions.get(i))&&LuaAutoModSamples.DONE.equals(actions.get(i+1)))
                    sampleDone=true;
            }
        }
        if(request.samplePrepared&&!sampleDone) {
            store.fail(id,"Incomplete AutoMod sample callback");
            reload();finishSlot(request.slot);return;
        }
        if (mutates || request.slot.inboxId!=0) {
            if (!script.allowStorage || request.storageVersion < 0) {
                metrics.inc(LuaEngineMetrics.Count.STORAGE_FAILURE);
                store.fail(id, "Lua storage action without permission");
                reload();
                finishSlot(request.slot);
                return;
            }
            io.post(() -> {
                if (!currentEvent(request) || (request.archiveWire != null &&
                        !LuaArchiveIdentity.currentNative(context, request.archiveWire))) {
                    metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
                    finishSlot(request.slot); return;
                }
                metrics.inc(LuaEngineMetrics.Count.STORAGE_TRANSACTION);
                long begin = System.nanoTime();
                try {
                    boolean wrote;
                    synchronized(store) {
                        if(!currentEvent(request)) {finishSlot(request.slot);return;}
                        wrote=store.commitStorage(id,request.server,request.storageVersion,actions,
                                request.slot.inboxId!=0?request.sourceId:null);
                        request.durableDecisionCommitted=request.autoPolicy>=0&&request.slot.inboxId!=0;
                    }
                    metrics.inc(wrote ? LuaEngineMetrics.Count.STORAGE_WRITE : LuaEngineMetrics.Count.STORAGE_NOOP);
                    if(request.slot.inboxId!=0) {
                        if(removeInbox(request.slot.inboxId,id,request.sourceId,true))
                            request.slot.inboxId=0;
                    }
                    enrichNativeAutoModLogs(request,actions);
                    main.post(() -> deliverCommittedActions(request, actions));
                } catch (IOException failure) {
                    metrics.inc(LuaEngineMetrics.Count.STORAGE_FAILURE);
                    // No warnings, kicks, bans or other effects from a failed transaction.
                    if (currentEvent(request)) {
                        store.fail(id, "Lua persistent data commit failed: " + failure.getMessage());
                        main.post(this::reload);
                    }
                    finishSlot(request.slot);
                } finally {
                    metrics.storage(System.nanoTime() - begin);
                }
            });
        } else if (hasNativeAutoModLog(request,actions)) {
            io.post(() -> {
                enrichNativeAutoModLogs(request,actions);
                main.post(() -> deliverCommittedActions(request,actions));
            });
        } else {
            deliverCommittedActions(request, actions);
        }
    }

    private boolean hasNativeAutoModLog(Pending request,ArrayList<String> actions) {
        if (request.archiveWire==null) return false;
        for (int i=0;i<actions.size();i+=3)
            if ("log".equals(actions.get(i)) && LuaAutoModReport.isNativeDetection(request.event,
                    request.server,request.channel,request.nick,actions.get(i+2))) return true;
        return false;
    }

    /** Worker-only enrichment after storage commit, and only for actual reports. */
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
            // Diagnostics must not prevent delivery of already committed moderation.
        }
    }

    /** Coordinator-only continuation; no new event or second slot is enqueued. */
    private void replayAutoModSamples(Pending request,String description) {
        String id=request.scriptId;
        LuaScriptStore.Script script=store.find(id);
        if(!currentEvent(request)||remote==null||script==null||
                !script.isEnabledOn(request.server)||!script.allowUserInfo||!script.allowStorage||
                !LuaModerationPolicy.v4Script(script)||!LuaArchiveIdentity.currentNative(context,request.archiveWire)) {
            metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
            finishSlot(request.slot);return;
        }
        try {
            LuaScriptStorage.Snapshot revision=store.prepareAutoModSamples(id,request.server,
                    request.storageVersion,request.channel,description);
            if(!currentEvent(request)||!LuaArchiveIdentity.currentNative(context,request.archiveWire)) {
                metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
                finishSlot(request.slot);return;
            }
            Bundle data=request.sampleReplay;
            request.sampleReplay=null;
            request.storageVersion=revision.version;
            data.putLong(LuaDiagnosticService.EXTRA_STORAGE_VERSION,revision.version);
            data.putStringArrayList(LuaDiagnosticService.EXTRA_STORAGE_PAIRS,revision.pairs());
            Message message=Message.obtain(null,LuaDiagnosticService.REQUEST_EVENT);
            message.setData(data);
            request.sentNanos=System.nanoTime();
            Messenger destination=remote;
            if(sendMessage(message,request)) {
                metrics.inc(LuaEngineMetrics.Count.IPC_SENT);
                metrics.inc(LuaEngineMetrics.Count.STORAGE_SNAPSHOT);
                sentStorageVersions.put(id,revision.version);
            } else {
                metrics.inc(LuaEngineMetrics.Count.IPC_FAILED);
                sentStorageVersions.remove(id);
                preserveInboxOnIpcFailure(request,destination);
                finishSlot(request.slot);
            }
        } catch(IOException failure) {
            metrics.inc(LuaEngineMetrics.Count.STORAGE_FAILURE);
            sentStorageVersions.remove(id);
            if(currentEvent(request)) {
                store.fail(id,"AutoMod samples unavailable: "+failure.getMessage());
                main.post(this::reload);
            }
            finishSlot(request.slot);
        }
    }

    private void deliverCommittedActions(Pending request, ArrayList<String> actions) {
        try {
            LuaScriptStore.Script script = store.find(request.scriptId);
            // A committed durable decision is independent of the sandbox load
            // epoch. Unchanged consent and the live network still gate effects.
            boolean committed=request.durableDecisionCommitted&&running&&
                    request.autoPolicy==currentInboxPolicy(request.scriptId)&&
                    !console.isPaused(request.server)&&console.generation(request.server)==request.generation;
            if ((!currentEvent(request)&&!committed) || script == null || !script.isEnabledOn(request.server)) {
                metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
                return;
            }
            if (request.archiveWire != null && !LuaArchiveIdentity.currentNative(context, request.archiveWire)) {
                metrics.inc(LuaEngineMetrics.Count.EFFECTS_SKIPPED);
                return;
            }
            applyCommittedActions(request, script, actions);
            metrics.inc(LuaEngineMetrics.Count.COMPLETED);
            metrics.total(System.nanoTime() - request.receivedNanos);
        } finally {
            finishSlot(request.slot);
        }
    }

    private boolean applyCommittedActions(Pending request, LuaScriptStore.Script script,
                                          ArrayList<String> actions) {
        String id = script.id;
        List<AutoEffect> automatic=new ArrayList<>();
        int policy=automaticEffect(script,request)?
                (request.autoPolicy>=0?request.autoPolicy:captureInboxPolicy(script)):-1;
        for (int i = 0; i < actions.size(); i += 3) {
            String kind = actions.get(i);
            String target = actions.get(i + 1);
            String value = actions.get(i + 2);
            if ("log".equals(kind)) {
                store.recordLog(id, value);
                console.log(request.server, script.name, value);
                // Automatic moderation decisions used to remain in /lua log only.
                // Show a bounded, sender/channel-verified notice on the Server tab
                // even when a warning is private or a requested action is denied.
                LuaAutoModReport.Notice report = LuaAutoModReport.notice(
                        request.event, request.server, request.channel, request.nick, value,
                        request.eventTimestamp, request.eventText);
                if (report != null) {
                    // Publish a generic observed moderation report to enabled Lua
                    // scripts; only an external script decides whether to archive it.
                    if (!"moderation_log".equals(request.event))
                        enqueueWithData("moderation_log", request.server, request.channel,
                                request.nick, LuaAutoModReport.canonicalLine(value), script.name, request.eventTimestamp,
                                null, null, null, null, null, request.sourceId);
                    try {
                        ServerConnectionInfo connection = ServerConnectionManager
                                .getInstance(context).getConnection(UUID.fromString(request.server));
                        if (connection != null && connection.getApiInstance() instanceof ServerConnectionApi) {
                            ((ServerConnectionApi) connection.getApiInstance()).getServerConnectionData()
                                    .getServerStatusData().addMessage(report);
                            if (report.expectsDelivery() || report.isWarning()) {
                                if (request.autoModNotice != null) request.ambiguousAutoModNotice = true;
                                request.autoModNotice = report;
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Local reporting must not interfere with IRC or moderation.
                    }
                }
            } else if ("send".equals(kind)) {
                // All persistent writes for this reply have already committed.
                io.post(() -> main.post(() ->
                        sendAuthorized(script, request, target, value)));
            } else if ("closepm".equals(kind)) {
                // Only a locally typed /lua mod close may clean up this script's tabs.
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
                if (!script.allowStorage || !target.isEmpty() || "journal_status".equals(request.event)) continue;
                io.post(() -> {
                    try {
                        journal.append(script.id, request.server, value);
                        journal.recordResult(script.id, request.server, true);
                        metrics.inc(LuaEngineMetrics.Count.JOURNAL_WRITE);
                    } catch (IOException error) {
                        journal.recordResult(script.id, request.server, false);
                        metrics.inc(LuaEngineMetrics.Count.JOURNAL_FAILURE);
                        console.log(request.server, script.name, "Lua journal append failed: " + error.getMessage());
                        enqueueOnly("journal_status", request.server, "", "", "append_failed", "error",
                                System.currentTimeMillis()/1000, script.id);
                    }
                });
            } else if ("jstats".equals(kind)) {
                if (!script.allowStorage || !"command".equals(request.event) || !target.isEmpty() || !"1".equals(value)) continue;
                io.post(() -> {
                    String result = journal.status(script.id, request.server) + " " +
                            metrics.count(LuaEngineMetrics.Count.INPUT_FULL) + " " +
                            metrics.count(LuaEngineMetrics.Count.SLOT_FULL) + " " +
                            metrics.count(LuaEngineMetrics.Count.IPC_FAILED);
                    enqueueOnly("journal_status", request.server, "", "", result, "stats",
                            System.currentTimeMillis()/1000, script.id);
                });
            } else if ("export".equals(kind)) {
                if (!script.allowStorage || !"command".equals(request.event) ||
                        !target.isEmpty() || !("1".equals(value) || value.matches("hours:[1-9][0-9]{0,3}"))) continue;
                final int hours = "1".equals(value) ? 0 : Integer.parseInt(value.substring(6));
                if (hours > 8760) continue;
                final long exportTime = request.eventTimestamp > 0 ? request.eventTimestamp : System.currentTimeMillis()/1000L;
                final String networkName = journalNetworkName(request.server);
                io.post(() -> {
                    try {
                        java.io.File snapshot = journal.snapshot(script.id, request.server, script.name,
                                networkName, hours, exportTime);
                        main.post(() -> {
                            try { journal.share(snapshot); }
                            catch (RuntimeException error) {
                                console.log(request.server, script.name,
                                        "Lua journal export unavailable");
                            }
                        });
                    } catch (IOException error) {
                        console.log(request.server, script.name,
                                "Lua journal export failed: " + error.getMessage());
                    }
                });
            } else if ("rotate".equals(kind) || "archive".equals(kind)) {
                // Explicit, script-controlled local command; no Collector-specific
                // moderation or collection logic runs in the Android host.
                if (!script.allowStorage || !"command".equals(request.event) ||
                        !target.isEmpty() || !"1".equals(value)) continue;
                // The old script already emits rotate/archive actions for these
                // commands. Only an explicit local Harvester command can opt into
                // the native verified save-and-confirm UI; no Lua deletion API.
                final boolean verifiedSave = "harvester.lua".equals(script.name) &&
                        (("rotate".equals(kind) && "harvester exportreset confirm".equals(
                                request.commandText.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "))) ||
                         ("archive".equals(kind) && "harvester archive confirm".equals(
                                request.commandText.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " "))));
                io.post(() -> {
                    try {
                        if (verifiedSave) {
                            java.io.File archive = "rotate".equals(kind)
                                    ? journal.rotateArchive(script.id, request.server)
                                    : journal.latestArchive(script.id, request.server);
                            String filename = LuaScriptJournal.archiveExportName(script.name,
                                    journalNetworkName(request.server), archive);
                            main.post(() -> {
                                try {
                                    LuaJournalExportActivity.open(context, script.id, request.server,
                                            archive.getName(), filename);
                                } catch (RuntimeException error) {
                                    console.log(request.server, script.name,
                                            "Lua journal save unavailable; archive retained");
                                }
                            });
                            return;
                        }
                        java.io.File snapshot = "rotate".equals(kind)
                                ? journal.rotate(script.id, request.server, script.name, journalNetworkName(request.server))
                                : journal.snapshotLastArchive(script.id, request.server, script.name, journalNetworkName(request.server));
                        main.post(() -> {
                            try { journal.share(snapshot); }
                            catch (RuntimeException error) {
                                console.log(request.server, script.name,
                                        "Lua archived journal share unavailable; archive retained");
                            }
                        });
                    } catch (IOException error) {
                        console.log(request.server, script.name,
                                "Lua archived journal operation failed: " + error.getMessage());
                    }
                });
            } else if ("query".equals(kind)) {
                LuaIdentityQuery query = LuaIdentityQuery.parse(target, value);
                if (query != null && subscriptions.usesIdentityV2(id, request.server) &&
                        ("c".equals(query.kind) || script.allowUserInfo) &&
                        query.permitted(request.event, request.channel,
                                request.eventText, request.commandText) &&
                        (!"identity".equals(request.event) || query.continues(request.identityQuery))) {
                    if (!enqueueWithData("identity", request.server, query.channel, "", "",
                            query.token, request.eventTimestamp, id, null, null, null, query))
                        store.recordLog(id, "Identity query not queued: " + query.token);
                } else {
                    store.recordLog(id, "Identity query rejected: invalid scope, parameters or continuation");
                }
            } else if ("history".equals(kind)) {
                lookupHistoryForScript(script, request, target, value);
            } else if ("store".equals(kind) || "erase".equals(kind)) {
                // Already committed atomically before any action was released.
                continue;
            } else if ("show".equals(kind) || "list".equals(kind)) {
                store.recordOutput(id, target, value, "list".equals(kind));
                if ("command".equals(request.event) || "identity".equals(request.event) ||
                        "journal_status".equals(request.event)) {
                    try {
                        ServerConnectionInfo conn = ServerConnectionManager.getInstance(context)
                                .getConnection(UUID.fromString(request.server));
                        if (conn != null && conn.isConnected() &&
                                conn.getApiInstance() instanceof ServerConnectionApi) {
                            String localText = "[Lua: " + script.name + "] " +
                                    target + ": " + ("list".equals(kind) ?
                                    value.replace('\n', ' ').replace('\r', ' ').substring(
                                            0, Math.min(180, value.length())) :
                                    value.replace('\n', ' ').replace('\r', ' '));
                            ((ServerConnectionApi) conn.getApiInstance())
                                    .getServerConnectionData().getServerStatusData()
                                    .addMessage(new StatusMessageInfo(null, new Date(),
                                            StatusMessageInfo.MessageType.NOTICE, localText));
                        }
                    } catch (RuntimeException ignored) {
                        // UI output is local only; disconnect must not interrupt scripts.
                    }
                }
            } else if ("mask".equals(kind)) {
                // Permit an explicitly named joined channel on this same network,
                // never an unrequested channel, pattern or remote event.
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
                    // Other scripts and manual moderation retain their original safeguards.
                    io.post(() -> scheduleModeration(script.id, request,
                            operation, target, value));
                }
            } else {
                store.fail(id, "Lua returned an unsupported action");
                reload();
                return true;
            }
        }
        if(!automatic.isEmpty())enqueueAutoEffects(script,request,automatic);
        return true;
    }

    private String journalNetworkName(String server) {
        try {
            ServerConnectionInfo connection = ServerConnectionManager.getInstance(context)
                    .getConnection(UUID.fromString(server));
            return connection == null ? null : connection.getName();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void sendAuthorized(LuaScriptStore.Script snapshot, Pending request,
                                String target, String text) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return;
        LuaScriptStore.Script current = store.find(snapshot.id);
        if (!LuaActionPolicy.permitsSend(current, request.server, request.channel,
                request.event, target, text)) return;

        long now = SystemClock.elapsedRealtime();
        String scriptNetwork = snapshot.id + ":" + request.server;
        if (now - lastScriptSend.getOrDefault(scriptNetwork, -SEND_INTERVAL_MS) <
                SEND_INTERVAL_MS ||
                now - lastServerSend.getOrDefault(request.server, -SERVER_INTERVAL_MS) <
                        SERVER_INTERVAL_MS) return;
        try {
            ServerConnectionInfo conn = ServerConnectionManager.getInstance(context)
                    .getConnection(UUID.fromString(request.server));
            if (conn == null || !conn.isConnected() || conn.getApiInstance() == null) return;
            // No raw IRC commands and no arbitrary target: only reply to the
            // incoming channel/private conversation on this explicitly approved server.
            conn.getApiInstance().sendMessage(target, text, null, null);
            lastScriptSend.put(scriptNetwork, now);
            lastServerSend.put(request.server, now);
        } catch (RuntimeException ignored) {
            // Scripts must never crash or block the client.
        }
    }

    /** This check is deliberately repeated when each delayed effect is sent.
     * History may survive a nick change, but a pending IRC command may not. */
    private boolean currentAutoModSender(LuaScriptStore.Script script,Pending request,
                                         ServerConnectionInfo connection,IRCConnection api,String nick) {
        if(!LuaModerationPolicy.v4Script(script)||!"message".equals(request.event))return true;
        ServerConnectionData live=api.getServerConnectionData();
        IrcIdentityCache cache=live.getIdentityCache();
        IrcIdentityCache.Identity current=cache.get(nick);
        String[] captured=request.archiveCapture;
        boolean valid=script.allowUserInfo&&current!=null&&captured!=null&&
                captured.length==LuaArchiveIdentity.CAPTURE_FIELDS&&
                connection.getIdentityArchiveNetwork().equals(captured[5])&&
                live.getSupportList().getCaseMapping().name().equals(captured[6])&&
                Long.toString(IdentityArchive.generation()).equals(captured[7])&&
                LuaModerationPolicy.isSelf(live.getSupportList().getCaseMapping(),nick,request.nick)&&
                LuaModerationPolicy.sameObservedSender(request.senderMembership,
                        cache.membershipToken(request.channel,nick),captured,current.ident,current.host,
                        current.account,current.accountKnown);
        if(!valid) {
            metrics.inc(LuaEngineMetrics.Count.STALE_MODERATION_TARGET);
            store.recordLog(script.id,"AutoMod: destinatario non piu verificabile; azione non inviata");
        }
        return valid;
    }

    /** Restricted outgoing PVT/NOTICE to the sender of a channel message. */
    private void sendDirectAuthorized(LuaScriptStore.Script snapshot, Pending request,
                                      String target, String text, boolean notice) {
        sendDirectAuthorized(snapshot,request,target,text,notice,false);
    }

    /** Positive: retry after rate limiter; zero: requested send; negative: rejected. */
    private long sendDirectAuthorized(LuaScriptStore.Script snapshot, Pending request,
                                     String target, String text, boolean notice,boolean defer) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return -1L;
        LuaScriptStore.Script current = store.find(snapshot.id);
        try {
            ServerConnectionInfo conn = ServerConnectionManager.getInstance(context)
                    .getConnection(UUID.fromString(request.server));
            if (conn == null || !conn.isConnected() ||
                    !(conn.getApiInstance() instanceof IRCConnection)) return -1L;
            IRCConnection api = (IRCConnection) conn.getApiInstance();
            if (!LuaActionPolicy.permitsDirectReply(current, request.server,
                    request.channel, request.event, request.nick, target, text,
                    api.getServerConnectionData().getSupportList().getCaseMapping()))
                return -1L;
            if (!api.getServerConnectionData().getSupportList()
                    .getSupportedChannelTypes().contains(request.channel.charAt(0)) ||
                    !ChannelOperatorUtils.isNickPresent(conn, request.channel, target))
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
                    metrics.inc(LuaEngineMetrics.Count.AUTO_TRANSPORT_WRITTEN);
                    logModerationSent(conn,current,request,request.channel,
                            notice?"NOTICE":"AVVISO PVT",target,"");
                }
                if(!notice&&!opened)main.post(() -> {
                    if(conn.hasOpenConversation(target)) {
                        privateTabs.track(request.server,snapshot.id,target);
                        watchScriptPrivateTabs(conn,request.server);
                    }
                });
            };
            io.mrarm.chatlib.ResponseErrorCallback failure=ignored -> {
                if(automatic)autoTransportFailed(conn,current,request,notice?"NOTICE":"AVVISO PVT");
            };
            if(notice)api.sendNotice(target,text,success,failure);
            else api.sendMessage(target,text,success,failure);
            if(automatic)metrics.inc(LuaEngineMetrics.Count.AUTO_TRANSPORT_REQUESTED);
            lastScriptSend.put(scriptNetwork, now);
            lastServerSend.put(request.server, now);
            return 0L;
        } catch (RuntimeException ignored) {
            // A stale nick or disconnected server must not crash TIARCA.
        }
        return -1L;
    }

    /** Keep ownership accurate when the user closes a private tab manually. */
    private void watchScriptPrivateTabs(ServerConnectionInfo connection, String server) {
        PrivateTabWatcher old = privateTabWatchers.get(server);
        if (old != null && old.connection == connection) return;
        if (old != null)
            old.connection.removeOnChannelListChangeListener(old.listener);
        ServerConnectionInfo.ChannelListChangeListener listener = (changed, channels) ->
                main.post(() -> {
                    privateTabs.prune(server, channels);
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
        LuaScriptStore.Script owner = scriptId == null ? null : store.find(scriptId);
        return owner != null && ("automod_unificato.lua".equals(owner.name) ||
                "automod_v4.lua".equals(owner.name) ||
                "automod_antiripetizione.lua".equals(owner.name));
    }

    /** User-approved close selection across all networks; no IRC commands are sent. */
    public void showPrivateCloseDialog(android.app.Activity activity) {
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
                new androidx.appcompat.app.AlertDialog.Builder(activity)
                        .setTitle(R.string.lua_close_pvt_title)
                        .setMessage(R.string.lua_close_pvt_empty)
                        .setPositiveButton("OK", null).show();
                return;
            }
            final boolean[] selection = new boolean[nicks.size()];
            for (int i = 0; i < selection.length; i++)
                selection[i] = isAutoModPrivateTab(
                        owners.get(i).getUUID().toString(), nicks.get(i));
            androidx.appcompat.app.AlertDialog.Builder builder =
                    new androidx.appcompat.app.AlertDialog.Builder(activity)
                            .setTitle(R.string.lua_close_pvt_title);
            android.content.Context dialogContext = builder.getContext();
            android.widget.LinearLayout root = new android.widget.LinearLayout(dialogContext);
            root.setOrientation(android.widget.LinearLayout.VERTICAL);
            android.widget.ListView list = new android.widget.ListView(dialogContext);
            list.setChoiceMode(android.widget.ListView.CHOICE_MODE_MULTIPLE);
            list.setAdapter(new android.widget.ArrayAdapter<>(dialogContext,
                    android.R.layout.simple_list_item_multiple_choice, labels));
            android.graphics.Rect visible = new android.graphics.Rect();
            activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
            float density = dialogContext.getResources().getDisplayMetrics().density;
            int available = visible.height() > 0 ? visible.height()
                    : dialogContext.getResources().getDisplayMetrics().heightPixels;
            int rowHeight = Math.round(56 * density);
            int listHeight = Math.min(rowHeight * labels.size(),
                    Math.max(rowHeight, (int) (available * 0.55f)));
            root.addView(list, new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, listHeight, 1f));
            android.widget.LinearLayout actions = new android.widget.LinearLayout(dialogContext);
            actions.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
            androidx.appcompat.widget.AppCompatButton selectAll = privateCloseButton(dialogContext);
            androidx.appcompat.widget.AppCompatButton cancel = privateCloseButton(dialogContext);
            androidx.appcompat.widget.AppCompatButton close = privateCloseButton(dialogContext);
            cancel.setText(R.string.action_cancel);
            for (android.widget.Button button : new android.widget.Button[]{selectAll, cancel, close})
                actions.addView(button, new android.widget.LinearLayout.LayoutParams(
                        0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            root.addView(actions, new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            androidx.appcompat.app.AlertDialog dialog = builder.setView(root).create();
            Runnable refresh = () -> {
                int count = 0;
                for (boolean item : selection) if (item) count++;
                selectAll.setText(count == selection.length ? R.string.lua_close_pvt_deselect_all
                        : R.string.lua_close_pvt_select_all);
                close.setText(activity.getString(R.string.lua_close_pvt_selected_count, count));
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
                        // Continue with the remaining user-approved tabs.
                    }
                }
                for (ServerConnectionInfo conn : owners)
                    privateTabs.prune(conn.getUUID().toString(), conn.getChannels());
                android.widget.Toast.makeText(activity,
                        activity.getString(R.string.lua_close_pvt_result,
                                closed, attempted - closed), android.widget.Toast.LENGTH_LONG).show();
                dialog.dismiss();
            });
            refresh.run();
            dialog.show();
        });
    }

    private static androidx.appcompat.widget.AppCompatButton privateCloseButton(android.content.Context context) {
        androidx.appcompat.widget.AppCompatButton button = new androidx.appcompat.widget.AppCompatButton(
                context, null, android.R.attr.borderlessButtonStyle);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(0, button.getPaddingTop(), 0, button.getPaddingBottom());
        button.setSingleLine(false);
        button.setTextColor(StyledAttributesHelper.getColor(
                context, R.attr.colorAccent, button.getCurrentTextColor()));
        return button;
    }

    /** Local-only cleanup. Does not send IRC messages or touch moderation history. */
    private void closeScriptPrivateTabs(LuaScriptStore.Script script, String server) {
        try {
            ServerConnectionInfo connection = ServerConnectionManager.getInstance(context)
                    .getConnection(UUID.fromString(server));
            if (connection == null) return;
            List<String> owned = privateTabs.take(server, script.id, connection.getChannels());
            if (!privateTabs.hasTracked(server)) unwatchScriptPrivateTabs(server);
            for (String nick : owned)
                if (connection.hasOpenConversation(nick))
                    connection.closePrivateConversation(nick, "");
            emitConsole(connection, "[Lua: " + script.name + "] PVT aperti dallo script chiusi: " +
                    owned.size());
        } catch (RuntimeException ignored) {
            // Closing an obsolete/disconnected tab must not interrupt Lua.
        }
    }

    /**
     * Runs on ioThread. Bounded outstanding actions prevent untrusted scripts from
     * building an unbounded backlog. Every queued action is revalidated on delivery.
     */

    private static boolean automaticEffect(LuaScriptStore.Script script,Pending request) {
        return queuedAutoMod(script)&&"message".equals(request.event);
    }

    private void clearModerationQueues() {
        moderationPacer.clear();
        metrics.add(LuaEngineMetrics.Count.AUTO_EFFECT_INVALIDATED,autoEffects.clear());
    }

    private void clearModerationQueues(String server) {
        moderationPacer.clearServer(server);
        metrics.add(LuaEngineMetrics.Count.AUTO_EFFECT_INVALIDATED,autoEffects.clearServer(server));
    }

    private void enqueueAutoEffects(LuaScriptStore.Script script,Pending request,List<AutoEffect> effects) {
        final boolean sanction=effects.stream().anyMatch(effect -> !effect.direct());
        if(!io.post(() -> {
            LuaAutoModEffectQueue.Entry<AutoEffect> head=autoEffects.offerBatch(request.server,sanction,effects);
            metrics.add(LuaEngineMetrics.Count.AUTO_EFFECT_QUEUED,effects.size());
            if(head!=null)runAutoEffect(head);
        })) {
            metrics.add(LuaEngineMetrics.Count.AUTO_EFFECT_INVALIDATED,effects.size());
            store.recordLog(script.id,"AutoMod: moderation worker unavailable");
        }
    }

    private LuaScriptStore.Script currentAutoEffect(LuaAutoModEffectQueue.Entry<AutoEffect> head) {
        if(!autoEffects.isHead(head))return null;
        AutoEffect effect=head.effect;
        Pending request=effect.request;
        LuaScriptStore.Script script=store.find(request.scriptId);
        if(!running||console.isPaused(request.server)||console.generation(request.server)!=request.generation||
                effect.policy<0||effect.policy!=currentInboxPolicy(request.scriptId)||!queuedAutoMod(script)||!script.allowUserInfo||
                !script.isEnabledOn(request.server)||!effect.hash.equals(script.sha256)||
                !LuaArchiveIdentity.currentNative(context,request.archiveWire)||
                (effect.direct()?!script.allowSend:!script.allowModeration))return null;
        return script;
    }

    private enum AutoEffectResult { SUBMITTED, REJECTED, INVALIDATED }

    private void finishAutoEffect(LuaAutoModEffectQueue.Entry<AutoEffect> head,AutoEffectResult result) {
        if(!autoEffects.isHead(head))return;
        metrics.inc(result==AutoEffectResult.SUBMITTED?LuaEngineMetrics.Count.AUTO_EFFECT_HANDLED:
                result==AutoEffectResult.REJECTED?LuaEngineMetrics.Count.AUTO_EFFECT_REJECTED:
                        LuaEngineMetrics.Count.AUTO_EFFECT_INVALIDATED);
        if(result!=AutoEffectResult.SUBMITTED) {
            Pending request=head.effect.request;
            String reason=result==AutoEffectResult.REJECTED?"non inviata":"invalidata";
            store.recordLog(request.scriptId,"AutoMod: "+head.effect.kind+" "+reason);
            main.post(() -> {
                try {
                    ServerConnectionInfo connection=ServerConnectionManager.getInstance(context)
                            .getConnection(UUID.fromString(request.server));
                    recordAutoModFailure(connection,request,head.effect.kind,reason);
                } catch(RuntimeException ignored) { }
            });
        }
        LuaAutoModEffectQueue.Entry<AutoEffect> next=autoEffects.complete(head);
        if(next!=null&&!io.post(() -> runAutoEffect(next)))clearModerationQueues(head.server);
    }

    private void waitAutoEffect(LuaAutoModEffectQueue.Entry<AutoEffect> head,long delay) {
        if(!autoEffects.isHead(head))return;
        metrics.inc(LuaEngineMetrics.Count.AUTO_EFFECT_WAIT);
        if(!io.postDelayed(() -> runAutoEffect(head),Math.max(1L,delay)))clearModerationQueues(head.server);
    }

    private boolean sanctionWarningHasPriority(LuaAutoModEffectQueue.Entry<AutoEffect> head) {
        if(head.sanction)return false;
        LuaAutoModEffectQueue.Entry<AutoEffect> priority=autoEffects.sanctionHead(head.server);
        return priority!=null&&priority.effect.direct()&&currentAutoEffect(priority)!=null;
    }

    /** One active head per network/lane. Only the warning belonging to the
     * sanction takes precedence over standalone warnings on the same network. */
    private void runAutoEffect(LuaAutoModEffectQueue.Entry<AutoEffect> head) {
        if(!autoEffects.isHead(head))return;
        if(currentAutoEffect(head)==null) {finishAutoEffect(head,AutoEffectResult.INVALIDATED);return;}
        AutoEffect effect=head.effect;
        Pending request=effect.request;
        if(effect.direct()) {
            if(sanctionWarningHasPriority(head)){waitAutoEffect(head,LuaModerationPacer.SPACING_MS);return;}
            if(!main.post(() -> {
                LuaScriptStore.Script script=currentAutoEffect(head);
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
        LuaModerationPacer.Slot slot=moderationPacer.reserve(head.server,request.scriptId,now);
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
        LuaScriptStore.Script script = store.find(scriptId);
        if (("eject".equals(kind) || "ejectr".equals(kind)) ?
                !LuaModerationPolicy.scopedEject(script, request.server, request.channel,
                        request.event, channel) :
                !LuaModerationPolicy.scoped(script, request.server, request.channel,
                        request.event, channel, true)) return;
        LuaModerationPacer.Slot slot = moderationPacer.reserve(
                request.server, scriptId, SystemClock.elapsedRealtime());
        if (slot == null) {
            store.recordLog(scriptId, "Moderation queue full or too old; action not scheduled");
            return;
        }
        if(!io.postDelayed(() -> runScheduledModeration(scriptId,request,kind,channel,value,slot),slot.delayMs))
            moderationPacer.complete(slot);
    }

    private void runScheduledModeration(String scriptId,Pending request,String kind,String channel,
                                        String value,LuaModerationPacer.Slot slot) {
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

    /**
     * Manual, atomic preflight of a multi-ban. All masks are derived from the
     * currently observed identity while the target is still present; after KICK
     * another membership lookup would lose the user.
     */
    private void performEject(ServerConnectionInfo connection, IRCConnection api,
                              LuaScriptStore.Script script, String channel, String value,
                              boolean realMask, Pending request, LuaModerationPacer.Slot slot,
                              boolean allowWhois) {
        if (value == null) return;
        String[] parts = value.split("\\t", -1);
        if (parts.length != 2) return;
        String nick = parts[0], reason = parts[1];
        if (!LuaModerationPolicy.validNick(nick) ||
                !LuaModerationPolicy.validReason(reason)) return;
        NickWithPrefix member = ChannelOperatorUtils.findMember(connection, channel, nick);
        if (!LuaModerationPolicy.liveTargetAllowed(connection.isConnected(),
                ChannelOperatorUtils.hasOperatorPrivileges(connection, channel, false),
                member != null,
                LuaModerationPolicy.isSelf(
                        api.getServerConnectionData().getSupportList().getCaseMapping(),
                        nick, connection.getUserNick()), nick) ||
                !LuaModerationPolicy.ejectableTarget(member)) return;

        IrcIdentityCache.Identity identity =
                api.getServerConnectionData().getIdentityCache().get(nick);
        String suffix = identity == null ? null :
                LuaModerationPolicy.revisedHost(identity.host);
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
        if (account != null && !LuaModerationPolicy.validNick(account)) {
            ejectFailure(connection, script.id, realMask, "invalid account");
            return;
        }
        OperatorCommandComposer.Dialect dialect = new OperatorCommandComposer.Dialect(
                api.getServerConnectionData().getSupportList().getExtban(),
                api.getServerConnectionData().getSupportList().getAccountExtban());
        if (realMask && (LuaModerationPolicy.timedEjectHostMasks(dialect, suffix) == null ||
                !"a:".equals(dialect.matching('a')))) {
            killFailure(connection, script.id, "RealMask extbans unsupported");
            return;
        }
        // The two host-wide restrictions are scoped acting extbans, each
        // expiring after 6h. Never toggle the channel-wide +N mode.
        List<String> timedHostMasks = realMask
                ? LuaModerationPolicy.timedEjectRealMasks(dialect, suffix, identity.realname)
                : LuaModerationPolicy.timedEjectHostMasks(dialect, suffix);
        if (realMask && timedHostMasks == null) {
            killFailure(connection, script.id, identity.realname == null ?
                    "realname unavailable" : "realname invalid or unsupported");
            return;
        }
        final String hostDuration = LuaModerationPolicy.EJECT_HOST_DURATION;
        if (timedHostMasks == null ||
                (account != null && !"R:".equals(dialect.matching('R'))) ||
                timedHostMasks.size() != 2 ||
                dialect.timedCommand(channel, hostDuration, timedHostMasks.get(0)) == null ||
                dialect.timedCommand(channel, hostDuration, timedHostMasks.get(1)) == null ||
                (realMask && !LuaModerationPolicy.validRealMaskCommands(channel, timedHostMasks))) {
            ejectFailure(connection, script.id, realMask, "timed host extbans unsupported");
            return;
        }
        // R: targets the observed NickServ account. These identity-based bans
        // are intentionally permanent, unlike the two host-scoped TBANs.
        List<String> masks = new ArrayList<>();
        if (account != null) masks.add("R:" + account);
        masks.add(nick + "!*@*");
        if (account != null && !account.equalsIgnoreCase(nick))
            masks.add(account + "!*@*");

        // Prepare the entire manual plan, but send nothing until the native
        // foreground dialog explicitly approves the selected, edited commands.
        List<String> commands = new ArrayList<>();
        for (String mask : timedHostMasks)
            commands.add("TBAN " + channel + " " + hostDuration + " " + mask);
        if (LuaModerationPolicy.targetHasVoice(member))
            commands.add("MODE " + channel + " -v " + nick);
        commands.add("KICK " + channel + " " + nick + " :" + reason);
        for (String mask : masks)
            commands.add("MODE " + channel + " +b " + mask);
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
            android.app.Activity activity = WarningHelper.getActivity();
            if (!LuaEjectConfirmation.show(activity, realMask, connection.getName(), channel,
                    nick, identity, commands, approved -> io.post(() -> scheduleConfirmedEject(
                            connection, api, script, request, channel, nick, realMask,
                            identity, membership, registration, extban, accountExtban, approved)),
                    () -> emitConsole(connection, (realMask ? "Kill: " : "Espelli: ") +
                            context.getString(R.string.lua_eject_cancelled)))) {
                ejectFailure(connection, script.id, realMask,
                        "confirmation unavailable or another confirmation is open");
            }
        });
    }

    private boolean ejectContextCurrent(ServerConnectionInfo connection, IRCConnection api,
                                        LuaScriptStore.Script original, Pending request, String channel,
                                        long registration, String extban, String accountExtban) {
        LuaScriptStore.Script current = store.find(original.id);
        return request.epoch == identityEpoch.get() && !console.isPaused(request.server) &&
                console.generation(request.server) == request.generation &&
                current != null && java.util.Objects.equals(original.sha256, current.sha256) &&
                LuaModerationPolicy.scopedEject(current, request.server, request.channel, request.event, channel) &&
                connection.isConnected() && connection.getApiInstance() == api &&
                api.getServerConnectionData().getRegistrationTimeMillis() == registration &&
                java.util.Objects.equals(extban, api.getServerConnectionData().getSupportList().getExtban()) &&
                java.util.Objects.equals(accountExtban, api.getServerConnectionData().getSupportList().getAccountExtban());
    }

    /** Re-enter pacing only after approval; waiting for the user holds no pacing slot. */
    private void scheduleConfirmedEject(ServerConnectionInfo connection, IRCConnection api,
                                        LuaScriptStore.Script script, Pending request, String channel,
                                        String nick, boolean realMask, IrcIdentityCache.Identity identity,
                                        Object membership, long registration, String extban,
                                        String accountExtban, List<String> approved) {
        LuaModerationPacer.Slot confirmed = moderationPacer.reserve(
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
                NickWithPrefix live = ChannelOperatorUtils.findMember(connection, channel, nick);
                IrcIdentityCache cache = api.getServerConnectionData().getIdentityCache();
                if (!LuaModerationPolicy.liveTargetAllowed(connection.isConnected(),
                        ChannelOperatorUtils.hasOperatorPrivileges(connection, channel, false),
                        live != null, LuaModerationPolicy.isSelf(
                                api.getServerConnectionData().getSupportList().getCaseMapping(),
                                nick, connection.getUserNick()), nick) ||
                        !LuaModerationPolicy.ejectableTarget(live) ||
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
                        // Membership is checked once before the batch: our own KICK
                        // removes it. Connection/permission checks still apply to every line.
                        if (!ejectContextCurrent(connection, api, script, request, channel,
                                registration, extban, accountExtban) ||
                                !ChannelOperatorUtils.hasOperatorPrivileges(connection, channel, false))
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
                        ": " + context.getString(R.string.lua_eject_sent, completed, checked.size()) +
                        "\n" + String.join("\n", checked.subList(0, completed));
                main.post(() -> emitConsole(connection, result));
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
        main.post(() -> emitConsole(connection, error));
    }

    /** Resume only the original, explicitly authorized local command, never a Lua callback. */
    private boolean killWhoisCurrent(ServerConnectionInfo connection, IRCConnection api,
                                     Pending request, LuaModerationPacer.Slot slot) {
        return moderationPacer.isCurrent(slot) &&
                !moderationPacer.isExpired(slot, SystemClock.elapsedRealtime()) &&
                request.epoch == identityEpoch.get() &&
                !console.isPaused(request.server) &&
                console.generation(request.server) == request.generation &&
                connection.isConnected() && connection.getApiInstance() == api;
    }

    private void requestEjectWhois(ServerConnectionInfo connection, IRCConnection api,
                                  LuaScriptStore.Script script, String channel, String value,
                                  String nick, IrcIdentityCache.Identity before,
                                  Pending request, LuaModerationPacer.Slot originalSlot,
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
        main.post(() -> emitConsole(connection, (realMask ? "Kill" : "Espelli") +
                ": WHOIS " + nick + " (identity incomplete)"));
        api.sendWhois(nick, info -> io.post(() -> {
            if (!killWhoisCurrent(connection, api, request, originalSlot) ||
                    api.getServerConnectionData().getRegistrationTimeMillis() != registration) return;
            if (info == null || info.getNick() == null ||
                    !api.getServerConnectionData().getSupportList().getCaseMapping().equals(nick, info.getNick()) ||
                    (membership != null && membership != cache.membershipToken(channel, nick)) ||
                    !LuaModerationPolicy.whoisMatchesKnownMask(knownIdent, knownHost,
                            info.getUser(), info.getHost()) || (realMask && info.getRealName() == null)) {
                ejectFailure(connection, scriptId, realMask, "WHOIS did not confirm the original target");
                return;
            }
            // Re-enter the existing pacer: a delayed reply must not bypass ordering or limits.
            LuaModerationPacer.Slot resume = moderationPacer.reserve(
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
                    LuaScriptStore.Script current = store.find(scriptId);
                    if (!LuaModerationPolicy.scopedEject(current, request.server, request.channel,
                            request.event, channel)) return;
                    IrcIdentityCache.Identity observed =
                            api.getServerConnectionData().getIdentityCache().get(nick);
                    if ((membership != null && membership != cache.membershipToken(channel, nick)) ||
                            observed == null || !LuaModerationPolicy.sameWhoisMask(
                            info.getUser(), info.getHost(), observed.ident, observed.host) ||
                            (realMask && !info.getRealName().equals(observed.realname))) {
                        ejectFailure(connection, scriptId, realMask, "target identity changed or WHOIS data unavailable");
                        return;
                    }
                    // Full live membership, OP, extban and mask validation again; no second WHOIS.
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

    /** Runs off the UI and IRC reader threads and rechecks consent at execution. */
    private boolean performIrcAction(String scriptId, Pending request, String kind,
                                  String channel, String value, LuaModerationPacer.Slot slot) {
        if (console.isPaused(request.server) ||
                console.generation(request.server) != request.generation) return false;
        LuaScriptStore.Script script = store.find(scriptId);
        boolean who = "who".equals(kind);
        if (("eject".equals(kind) || "ejectr".equals(kind)) ?
                !LuaModerationPolicy.scopedEject(script, request.server, request.channel,
                        request.event, channel) :
                !LuaModerationPolicy.scoped(script, request.server, request.channel,
                        request.event, channel, !who)) return false;
        try {
            ServerConnectionInfo connection = ServerConnectionManager.getInstance(context)
                    .getConnection(UUID.fromString(request.server));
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
                        new String[]{channel, "%tnuhaf," + IrcIdentityCache.whoxToken()} :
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
                // Parsed and validated above; permission checked against the
                // live account below, never against only the Lua claim.
            } else if (compound) {
                if (value == null) return false;
                String[] fields = value.split("\\t", -1);
                if (fields.length != ("kban".equals(kind) ? 2 : 3)) return false;
                nick = fields[0];
                if ("ktban".equals(kind)) {
                    mode = fields[1];
                    reason = fields[2];
                } else reason = fields[1];
                if (!LuaModerationPolicy.validReason(reason)) return false;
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
                    ChannelOperatorUtils.findMember(connection, channel, nick);
            if (!LuaModerationPolicy.liveTargetAllowed(
                    connection.isConnected(),
                    ChannelOperatorUtils.hasOperatorPrivileges(connection, channel, false),
                    targetMember != null,
                    LuaModerationPolicy.isSelf(
                            api.getServerConnectionData().getSupportList().getCaseMapping(),
                            nick, connection.getUserNick()),
                    nick)) return false;
            // V4 may moderate its own voiced sender. Other ordinary scripts
            // cannot moderate prefixed users. An explicit blacklist requires that
            // the target is the event sender AND a live observed IRC account
            // matches the claim, with user-info and moderation consent.
            IrcIdentityCache.Identity liveIdentity =
                    api.getServerConnectionData().getIdentityCache().get(nick);
            if(!currentAutoModSender(script,request,connection,api,nick))return false;
            if (blacklistOverride &&
                    !LuaModerationPolicy.blacklistOverrideAllowed(script,
                            request.server, request.event, request.nick, nick,
                            claimedAccount, liveIdentity == null ? null :
                            liveIdentity.account, liveIdentity != null &&
                            liveIdentity.accountKnown,
                            api.getServerConnectionData().getSupportList()
                                    .getCaseMapping())) return false;
            boolean v4Voice = LuaModerationPolicy.v4VoiceTarget(script, targetMember) &&
                    "message".equals(request.event) &&
                    LuaModerationPolicy.isSelf(
                            api.getServerConnectionData().getSupportList().getCaseMapping(),
                            nick, request.nick);
            if (!"mode".equals(kind) && !blacklistOverride && !v4Voice &&
                    !LuaModerationPolicy.unprivilegedTarget(targetMember)) return false;
            if (compound) {
                // Validate both commands while the target is still in the channel.
                // The cached host is captured BEFORE the KICK.
                IrcIdentityCache.Identity identity =
                        api.getServerConnectionData().getIdentityCache().get(nick);
                if (identity == null ||
                        !LuaModerationPolicy.validBanHost(identity.host)) return false;
                String baseMask = "*!*@" + identity.host;
                String banVerb;
                String[] banArgs;
                if ("ktban".equals(kind)) {
                    if (!mode.matches("(?i)[1-9][0-9]?[hmd]")) return false;
                    OperatorCommandComposer.Dialect dialect =
                            new OperatorCommandComposer.Dialect(
                                    api.getServerConnectionData().getSupportList().getExtban(),
                                    api.getServerConnectionData().getSupportList().getAccountExtban());
                    String timed = dialect.timedCommand(channel, mode, baseMask);
                    if (timed == null) return false;
                    if (dialect.isInspStyle()) {
                        banVerb = "TBAN";
                        banArgs = new String[]{channel, mode, baseMask};
                    } else if (dialect.isUnrealStyle()) {
                        banVerb = "MODE";
                        banArgs = new String[]{channel, "+b",
                                timed.substring(timed.lastIndexOf(' ') + 1)};
                    } else return false;
                } else {
                    banVerb = "MODE";
                    banArgs = new String[]{channel, "+b", baseMask};
                }
                // Send in the requested order. A second membership lookup
                // after KICK would incorrectly suppress the BAN.
                submitModerationCommand(connection,api,script,request,"KICK",true,
                        new String[]{channel,nick,reason},channel,"KICK",nick,"motivo: "+reason);
                submitModerationCommand(connection,api,script,request,banVerb,false,banArgs,channel,
                        "ktban".equals(kind)?"BAN temporaneo":"BAN",nick,
                        "ktban".equals(kind)?"durata: "+mode:"");
            } else if ("kick".equals(kind)) {
                if (!LuaModerationPolicy.validReason(reason)) return false;
                submitModerationCommand(connection,api,script,request,"KICK",true,
                        new String[]{channel,nick,reason},channel,"KICK",nick,"motivo: "+reason);
            } else if ("mode".equals(kind)) {
                if (!LuaModerationPolicy.permittedMode(mode)) return false;
                submitModerationCommand(connection,api,script,request,"MODE",false,
                        new String[]{channel,mode,nick},channel,"MODE",nick,mode);
            } else {
                IrcIdentityCache.Identity identity =
                        api.getServerConnectionData().getIdentityCache().get(nick);
                if (identity == null ||
                        !LuaModerationPolicy.validBanHost(identity.host)) return false;
                String baseMask = "*!*@" + identity.host;
                OperatorCommandComposer.Dialect dialect =
                        new OperatorCommandComposer.Dialect(
                                api.getServerConnectionData().getSupportList().getExtban(),
                                api.getServerConnectionData().getSupportList().getAccountExtban());
                String timedMaskBase = LuaModerationPolicy.v4Script(script) &&
                        LuaModerationPolicy.validObservedAccount(identity.account, identity.accountKnown) &&
                        "R:".equals(dialect.matching('R')) ?
                        "R:" + identity.account : baseMask;
                if ("mute".equals(kind)) {
                    String token = dialect.acting('m');
                    if (token == null) return false; // Network has no known mute extban.
                    submitModerationCommand(connection,api,script,request,"MODE",false,
                            new String[]{channel,"+b",token+baseMask},channel,"MUTE",nick,"");
                } else if ("tmute".equals(kind)) {
                    String acting = dialect.acting('m');
                    if (acting == null || !mode.matches("(?i)[1-9][0-9]?[hmd]")) return false;
                    String mask = acting + timedMaskBase;
                    String timed = LuaModerationPolicy.v4Script(script) ?
                            dialect.timedCommand(channel, mode, mask) :
                            LuaModerationPolicy.timedMuteCommand(dialect, channel, mode, identity.host);
                    if (timed == null) return false;
                    if (dialect.isInspStyle()) {
                        submitModerationCommand(connection,api,script,request,"TBAN",false,
                                new String[]{channel,mode,mask},channel,"MUTE temporaneo",nick,"durata: "+mode);
                    } else if (dialect.isUnrealStyle()) {
                        submitModerationCommand(connection,api,script,request,"MODE",false,
                                new String[]{channel,"+b",timed.substring(timed.lastIndexOf(' ')+1)},
                                channel,"MUTE temporaneo",nick,"durata: "+mode);
                    } else return false;
                } else if ("tban".equals(kind)) {
                    if (!mode.matches("(?i)[1-9][0-9]?[hmd]")) return false;
                    String timed = dialect.timedCommand(channel, mode, timedMaskBase);
                    if (timed == null) return false; // Do not invent an unsupported syntax.
                    if (dialect.isInspStyle()) {
                        submitModerationCommand(connection,api,script,request,"TBAN",false,
                                new String[]{channel,mode,timedMaskBase},channel,"BAN temporaneo",nick,"durata: "+mode);
                    } else if (dialect.isUnrealStyle()) {
                        String timedMask = timed.substring(timed.lastIndexOf(' ') + 1);
                        submitModerationCommand(connection,api,script,request,"MODE",false,
                                new String[]{channel,"+b",timedMask},channel,"BAN temporaneo",nick,"durata: "+mode);
                    } else return false;
                } else {
                    submitModerationCommand(connection,api,script,request,"MODE",false,
                            new String[]{channel,"+b",baseMask},channel,"BAN",nick,"");
                }
            }
            return true;
        } catch (RuntimeException ignored) {
            // IRC callbacks, disconnects and partial rosters must never crash TIARCA.
            return false;
        }
    }

}
