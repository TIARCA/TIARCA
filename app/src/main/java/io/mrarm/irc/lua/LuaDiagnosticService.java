package io.mrarm.irc.lua;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;

/** Diagnostics only. No raw user script, file, network or IRC API is exposed. */
public final class LuaDiagnosticService extends Service {
    public static final int REQUEST_PROBE = 1;
    public static final int RESPONSE_PROBE = 2;
    public static final int REQUEST_LOAD = 3;
    public static final int REQUEST_EVENT = 4;
    public static final int REQUEST_RESET = 5;
    public static final int RESPONSE_SCRIPT = 6;
    public static final int RESPONSE_SCRIPT_STARTED = 7;
    public static final String EXTRA_SCRIPT_ID = "script_id";
    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_EVENT = "event";
    public static final String EXTRA_SERVER = "server";
    public static final String EXTRA_CHANNEL = "channel";
    public static final String EXTRA_NICK = "nick";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_MESSAGE_TYPE = "message_type";
    public static final String EXTRA_HISTORY_IDENT = "history_ident";
    public static final String EXTRA_SENDER = "sender";
    public static final String EXTRA_ROSTER_REALNAMES = "roster_realnames";
    public static final String EXTRA_CHANNEL_STATE = "channel_state";
    public static final String EXTRA_SOURCE_ID = "source_id";
    public static final String EXTRA_HISTORY_HOST = "history_host";
    public static final String EXTRA_TIME = "time";
    public static final String EXTRA_CHANNEL_NAMES = "channel_names";
    public static final String EXTRA_CHANNEL_COUNTS = "channel_counts";
    public static final String EXTRA_CHANNELS_TRUNCATED = "channels_truncated";
    public static final String EXTRA_USER_FIELDS = "user_fields";
    public static final String EXTRA_USERS_TRUNCATED = "users_truncated";
    public static final String EXTRA_CAN_READ_USERS = "can_read_users";
    public static final String EXTRA_STORAGE_PAIRS = "storage_pairs";
    public static final String EXTRA_STORAGE_VERSION = "storage_version";
    public static final String EXTRA_CAN_STORE = "can_store";
    public static final String EXTRA_REQUEST_ID = "request_id";
    public static final String EXTRA_ACTIONS = "actions";
    // Keep in sync with MAX_ACTIONS in lua_script_runtime.c. Each action is a triple.
    public static final int MAX_ACTIONS = 32;
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_EVENT_MASK = "event_mask";
    public static final String EXTRA_LUA_BYTES = "lua_bytes";
    public static final String EXTRA_NATIVE_NANOS = "native_nanos";
    public static final String EXTRA_SCENARIO = "scenario";
    public static final String EXTRA_RESULT = "result";
    public static final String EXTRA_ISOLATED = "isolated";
    public static final String EXTRA_PID = "pid";
    public static final String EXTRA_PROCESS_UID = "process_uid";
    public static final String EXTRA_PROCESS_NAME = "process_name";
    public static final String EXTRA_STARTED_AT = "started_at";

    private static final long SCRIPT_TIMEOUT_MS = 3000L;
    private final Handler watchdog = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.atomic.AtomicInteger activeCall =
            new java.util.concurrent.atomic.AtomicInteger();
    private HandlerThread worker;
    private Messenger messenger;
    // Only the isolated worker accesses these overrides; scripts on other
    // networks continue using their original VM without interruption.
    private final java.util.Map<String, String> scopedRuntimeIds =
            new java.util.HashMap<>();
    private final LuaStorageMirror storageMirror = new LuaStorageMirror();

    @Override public void onCreate() {
        super.onCreate();
        if (!Process.isIsolated())
            throw new SecurityException("Lua must run in an isolated process");
        worker = new HandlerThread("tiarca-lua-experimental");
        worker.start();
        messenger = new Messenger(new Handler(worker.getLooper(), this::handle));
    }

    @Override public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    private boolean handle(Message message) {
        if (message.what == REQUEST_RESET) {
            NativeLuaRuntime.clear();
            scopedRuntimeIds.clear();
            storageMirror.clear();
            return true;
        }
        if (message.what == REQUEST_LOAD || message.what == REQUEST_EVENT) {
            handleUserScript(message);
            return true;
        }
        if (message.what != REQUEST_PROBE || message.replyTo == null)
            return true;
        String scenario = message.getData().getString(EXTRA_SCENARIO, "");
        String result;
        switch (scenario) {
            case "arithmetic":
                result = NativeLuaProbe.runProbe("result = 6 * 7");
                break;
            case "denied":
                result = NativeLuaProbe.runProbe(
                        "result = type(io)..':'..type(os)..':'..type(package)..':'..type(debug)");
                break;
            case "loop":
                result = NativeLuaProbe.runProbe("while true do end");
                break;
            case "memory":
                result = NativeLuaProbe.runProbe("result = string.rep('a', 32 * 1024 * 1024)");
                break;
            case "crash":
                // Kills *only* this isolated Android process. The IRC client must survive.
                Process.killProcess(Process.myPid());
                return true;
            default:
                result = "ERROR: unsupported diagnostic";
        }
        Message response = Message.obtain(null, RESPONSE_PROBE);
        Bundle payload = new Bundle();
        payload.putString(EXTRA_RESULT, result);
        payload.putBoolean(EXTRA_ISOLATED, Process.isIsolated());
        payload.putInt(EXTRA_PID, Process.myPid());
        response.setData(payload);
        try {
            message.replyTo.send(response);
        } catch (RemoteException ignored) {
            // The requesting Activity stopped.
        }
        return true;
    }

    private void handleUserScript(Message message) {
        if (message.replyTo == null) return;
        // Confirm execution, not mere Binder queueing, for accurate crash
        // attribution in the main process.
        Message started = Message.obtain(null, RESPONSE_SCRIPT_STARTED);
        Bundle startedData = new Bundle();
        startedData.putString(EXTRA_SCRIPT_ID,
                message.getData().getString(EXTRA_SCRIPT_ID));
        startedData.putInt(EXTRA_REQUEST_ID,
                message.getData().getInt(EXTRA_REQUEST_ID));
        // Host-only metadata; never read from Lua or exposed as script input.
        startedData.putInt(EXTRA_PID, Process.myPid());
        startedData.putInt(EXTRA_PROCESS_UID, Process.myUid());
        startedData.putString(EXTRA_PROCESS_NAME, android.app.Application.getProcessName());
        startedData.putLong(EXTRA_STARTED_AT, System.currentTimeMillis());
        started.setData(startedData);
        try {
            message.replyTo.send(started);
        } catch (RemoteException ignored) {
            return;
        }
        // Lua runs on a worker. The independent main looper is the watchdog:
        // a non-returning native function cannot bypass this by missing Lua
        // instruction hooks. Only this isolated process is terminated.
        final int generation = activeCall.incrementAndGet();
        Runnable timeout = () -> {
            if (activeCall.get() != generation) return;
            // Best-effort precise timeout result before killing the stuck
            // isolated process. The native call itself cannot be interrupted.
            Message response = Message.obtain(null, RESPONSE_SCRIPT);
            Bundle payload = new Bundle();
            payload.putString(EXTRA_SCRIPT_ID,
                    message.getData().getString(EXTRA_SCRIPT_ID));
            payload.putInt(EXTRA_REQUEST_ID,
                    message.getData().getInt(EXTRA_REQUEST_ID));
            payload.putString(EXTRA_STATUS, "ERROR: Lua execution exceeded 3-second watchdog");
            payload.putStringArrayList(EXTRA_ACTIONS, new java.util.ArrayList<>());
            response.setData(payload);
            try {
                message.replyTo.send(response);
            } catch (RemoteException ignored) {
                // Main process is gone; still terminate the isolated service.
            } finally {
                Process.killProcess(Process.myPid());
            }
        };
        watchdog.postDelayed(timeout, SCRIPT_TIMEOUT_MS);
        try {
            handleScriptWithinBudget(message);
        } finally {
            activeCall.incrementAndGet();
            watchdog.removeCallbacks(timeout);
        }
    }

    private void handleScriptWithinBudget(Message message) {
        Bundle request = message.getData();
        String scriptId = request.getString(EXTRA_SCRIPT_ID);
        if (scriptId == null || scriptId.length() != 36) return;

        String status;
        java.util.ArrayList<String> actions = new java.util.ArrayList<>();
        try {
            if (message.what == REQUEST_LOAD) {
                byte[] source = request.getByteArray(EXTRA_SOURCE);
                String network = request.getString(EXTRA_SERVER, "");
                boolean scoped = !network.isEmpty();
                String runtimeId = scriptId;
                if (scoped) {
                    try {
                        if (!java.util.UUID.fromString(network).toString()
                                .equalsIgnoreCase(network))
                            throw new IllegalArgumentException("invalid network");
                        // Deterministic, 36-character VM ID accepted by the existing JNI.
                        runtimeId = java.util.UUID.nameUUIDFromBytes(
                                (scriptId + ":" + network).getBytes(
                                        java.nio.charset.StandardCharsets.UTF_8)).toString();
                    } catch (IllegalArgumentException invalid) {
                        status = "ERROR: invalid restart network";
                        returnReply(message, scriptId, status, actions);
                        return;
                    }
                }
                status = source == null || source.length > LuaScriptStore.MAX_SOURCE_BYTES
                        ? "ERROR: source too large or missing"
                        : NativeLuaRuntime.decode(NativeLuaRuntime.load(runtimeId, source));
                if ("OK".equals(status))
                    request.putInt(EXTRA_EVENT_MASK, NativeLuaRuntime.eventMask(runtimeId));
                if (scoped) {
                    if ("OK".equals(status)) scopedRuntimeIds.put(scriptId + ":" + network, runtimeId);
                    else scopedRuntimeIds.remove(scriptId + ":" + network);
                }
            } else {
                status = dispatchEvent(scriptId, request, actions);
            }
        } catch (RuntimeException error) {
            status = "ERROR: Lua runtime exception";
        }

        returnReply(message, scriptId, status, actions);
    }

    /** Validate each IPC section before passing it to the isolated native VM. */
    private String dispatchEvent(String scriptId, Bundle request, java.util.ArrayList<String> actions) {
        String event = request.getString(EXTRA_EVENT, "");
        String server = request.getString(EXTRA_SERVER, "");
        String channel = request.getString(EXTRA_CHANNEL, "");
        String nick = request.getString(EXTRA_NICK, "");
        String text = request.getString(EXTRA_TEXT, "");
        if (server.length() != 36 || channel.length() > 64 || nick.length() > 64 ||
                text.length() > 1024 || LuaEventSubscriptions.eventIndex(event) < 0)
            return "ERROR: invalid event";
        byte[] channelBytes = NativeLuaRuntime.utf8(channel);
        byte[] nickBytes = NativeLuaRuntime.utf8(nick);
        byte[] textBytes = NativeLuaRuntime.utf8(text);
        if (channelBytes.length > 96 || nickBytes.length > 96 || textBytes.length > 2048)
            return "ERROR: invalid event";

        java.util.ArrayList<String> names = request.getStringArrayList(EXTRA_CHANNEL_NAMES);
        int[] counts = request.getIntArray(EXTRA_CHANNEL_COUNTS);
        java.util.ArrayList<String> members = request.getStringArrayList(EXTRA_USER_FIELDS);
        java.util.ArrayList<String> stored = request.getStringArrayList(EXTRA_STORAGE_PAIRS);
        boolean canStore = request.getBoolean(EXTRA_CAN_STORE, false);
        boolean canRead = request.getBoolean(EXTRA_CAN_READ_USERS, false);
        long version = request.getLong(EXTRA_STORAGE_VERSION, -1);
        if (names == null || counts == null || names.size() != counts.length ||
                names.size() > LuaChannelSnapshot.MAX_CHANNELS || members == null ||
                members.size() > LuaUserSnapshot.MAX_USERS * LuaUserSnapshot.FIELDS ||
                members.size() % LuaUserSnapshot.FIELDS != 0 ||
                (stored != null && (stored.size() > LuaScriptStorage.MAX_KEYS * 2 || stored.size() % 2 != 0)) ||
                (!canStore && (stored == null || !stored.isEmpty())))
            return "ERROR: invalid channel snapshot";

        byte[][] channels = new byte[names.size()][];
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            if (!safeField(name) || name.isEmpty() || name.length() > 64 || counts[i] < 0)
                return "ERROR: invalid channel snapshot";
            channels[i] = NativeLuaRuntime.utf8(name);
            if (channels[i].length > 96) return "ERROR: invalid channel snapshot";
        }
        byte[][] users = new byte[members.size()][];
        for (int i = 0; i < members.size(); i++) {
            String value = members.get(i);
            int field = i % LuaUserSnapshot.FIELDS;
            int limit = field == 3 ? 256 : field == 1 ? 32 : 96;
            if (!safeField(value) || (field == 0 && value.isEmpty()))
                return "ERROR: invalid user snapshot";
            users[i] = NativeLuaRuntime.utf8(value);
            if (users[i].length >= limit) return "ERROR: invalid user snapshot";
        }
        byte[][] storagePairs = storageMirror.resolve(scriptId, version, canStore, stored);
        if (storagePairs == null) return "ERROR: invalid or missing Lua storage revision";

        byte[][] identity = new byte[0][];
        byte[][] realnames = new byte[0][];
        byte[][] channelState = null;
        if (canRead) {
            if ("history".equals(event)) {
                identity = new byte[][] {
                    NativeLuaRuntime.utf8(request.getString(EXTRA_HISTORY_IDENT, "")),
                    NativeLuaRuntime.utf8(request.getString(EXTRA_HISTORY_HOST, ""))
                };
            } else {
                String[] sender = request.getStringArray(EXTRA_SENDER);
                if (sender != null && (sender.length == 4 || sender.length == 5 ||
                        (sender.length == 6 && "message".equals(event)))) {
                    identity = checkedFields(java.util.Arrays.asList(sender), new int[]{95,255,31,95,257,1600});
                    if (identity == null) identity = new byte[0][];
                }
            }
            java.util.ArrayList<String> extra = request.getStringArrayList(EXTRA_ROSTER_REALNAMES);
            if (extra != null && extra.size() == members.size() / LuaUserSnapshot.FIELDS && !extra.isEmpty()) {
                realnames = new byte[extra.size()][];
                for (int i = 0; i < extra.size(); i++)
                    realnames[i] = NativeLuaRuntime.utf8(LuaIdentityQuery.valid(extra.get(i), 257) ? extra.get(i) : "");
            }
            java.util.ArrayList<String> modes = request.getStringArrayList(EXTRA_CHANNEL_STATE);
            if ("identity".equals(event) && modes != null && modes.size() <= 64 * 3 && modes.size() % 3 == 0)
                channelState = checkedFields(modes, new int[]{8,512,32});
        }

        String runtimeId = scopedRuntimeIds.getOrDefault(scriptId + ":" + server, scriptId);
        long nativeStart = System.nanoTime();
        byte[][] result = NativeLuaRuntime.dispatchWithMetadata(runtimeId, event,
                NativeLuaRuntime.utf8(server), channelBytes, nickBytes, textBytes,
                NativeLuaRuntime.utf8(request.getString(EXTRA_MESSAGE_TYPE, "")), request.getLong(EXTRA_TIME),
                channels, counts, request.getBoolean(EXTRA_CHANNELS_TRUNCATED, false), users,
                request.getBoolean(EXTRA_USERS_TRUNCATED, false), canRead, storagePairs, canStore,
                identity, version, NativeLuaRuntime.utf8(request.getString(EXTRA_SOURCE_ID, "")), realnames, channelState);
        request.putLong(EXTRA_NATIVE_NANOS, System.nanoTime() - nativeStart);
        if (result == null || result.length < 1 || (result.length - 1) % 3 != 0 ||
                result.length > 1 + MAX_ACTIONS * 3)
            return "ERROR: Lua script not loaded";
        String status = NativeLuaRuntime.decode(result[0]);
        if ("OK".equals(status))
            for (int i = 1; i < result.length; i++) actions.add(NativeLuaRuntime.decode(result[i]));
        return status;
    }

    private static boolean safeField(String value) {
        return value != null && value.indexOf('\0') < 0 && value.indexOf('\r') < 0 && value.indexOf('\n') < 0;
    }

    private static byte[][] checkedFields(java.util.List<String> values, int[] caps) {
        byte[][] result = new byte[values.size()][];
        for (int i = 0; i < values.size(); i++) {
            String value = values.get(i);
            if (!LuaIdentityQuery.valid(value, caps[i % caps.length])) return null;
            result[i] = NativeLuaRuntime.utf8(value);
        }
        return result;
    }

    private void returnReply(Message message, String scriptId, String status,
                             java.util.ArrayList<String> actions) {
        Message response = Message.obtain(null, RESPONSE_SCRIPT);
        Bundle payload = new Bundle();
        payload.putString(EXTRA_SCRIPT_ID, scriptId);
        payload.putInt(EXTRA_REQUEST_ID, message.getData().getInt(EXTRA_REQUEST_ID));
        payload.putString(EXTRA_STATUS, status);
        payload.putLong(EXTRA_LUA_BYTES, NativeLuaRuntime.allocatedBytes());
        payload.putLong(EXTRA_NATIVE_NANOS, message.getData().getLong(EXTRA_NATIVE_NANOS, -1));
        if (message.what == REQUEST_LOAD && "OK".equals(status))
            payload.putInt(EXTRA_EVENT_MASK, message.getData().getInt(EXTRA_EVENT_MASK, -1));
        payload.putStringArrayList(EXTRA_ACTIONS, actions);
        response.setData(payload);
        try {
            message.replyTo.send(response);
        } catch (RemoteException ignored) {
            // Requesting process has already gone away.
        }
    }

    @Override public void onDestroy() {
        if (worker != null) worker.quitSafely();
        super.onDestroy();
    }
}
