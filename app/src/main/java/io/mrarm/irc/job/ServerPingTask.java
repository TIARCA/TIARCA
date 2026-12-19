package io.mrarm.irc.job;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import io.mrarm.chatlib.ChatApi;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;

public class ServerPingTask {

    private static final long PING_TASK_TIMEOUT_MS = 30 * 1000L;

    public static void pingServers(Context ctx, DoneCallback cb) {
        // A periodic ping is for existing connections, not a way to resurrect a dead
        // application or start an IRC foreground service from the background.
        if (!ServerConnectionManager.hasInstance()) {
            io.mrarm.irc.util.DiagnosticLog.d(ctx, "SERVICE", () -> "Ping skipped: no active connection manager");
            cb.onDone();
            return;
        }
        List<ServerConnectionInfo> servers =
                ServerConnectionManager.getInstance(ctx).getConnections();
        List<IRCConnection> serversToPing = new ArrayList<>();
        for (ServerConnectionInfo c : servers) {
            if (!c.isConnected())
                continue;
            ChatApi api = c.getApiInstance();
            if (api != null && api instanceof IRCConnection)
                serversToPing.add((IRCConnection) api);
        }
        if (serversToPing.size() == 0) {
            Log.d("ServerPingTask", "No servers to ping");
            cb.onDone();
            return;
        }
        Log.d("ServerPingTask", "Pinging " + serversToPing.size() + " servers");
        AtomicInteger countdownInteger = new AtomicInteger(serversToPing.size());
        AtomicBoolean completed = new AtomicBoolean(false);
        Handler handler = new Handler(Looper.getMainLooper());
        Runnable finish = () -> {
            if (completed.compareAndSet(false, true)) {
                Log.d("ServerPingTask", "Task has been completed");
                cb.onDone();
            }
        };
        List<Runnable> deadlines=new ArrayList<>();
        for (IRCConnection api : serversToPing) {
            Runnable pingCompleteCb = () -> {
                Log.d("ServerPingTask", "Ping received from a server");
                if (!completed.get() && countdownInteger.decrementAndGet() == 0)
                    finish.run();
            };
            try {
                java.util.concurrent.Future<Void> probe=api.sendPing(v->pingCompleteCb.run(),
                        e->pingCompleteCb.run());
                deadlines.add(()->expire(handler,api,probe));
            } catch (RuntimeException e) {
                Log.w("ServerPingTask", "Could not send ping", e);
                pingCompleteCb.run();
            }
        }
        handler.postDelayed(()->{
            if(!completed.get()){
                for(Runnable deadline:deadlines)deadline.run();
                finish.run();
            }
        },PING_TASK_TIMEOUT_MS);
    }


    private static void expire(Handler handler,IRCConnection api,java.util.concurrent.Future<Void> probe){
        long remaining=api.expirePing(probe,PING_TASK_TIMEOUT_MS);
        if(remaining>0)handler.postDelayed(()->expire(handler,api,probe),remaining);
    }

    public interface DoneCallback {

        void onDone();

    }

}
