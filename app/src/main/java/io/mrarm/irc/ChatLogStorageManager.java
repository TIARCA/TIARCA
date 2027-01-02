package io.mrarm.irc;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.PrivateHistoryManager;
import io.mrarm.irc.util.PoolSerialExecutor;
import java.util.*;
import java.util.concurrent.Executor;

/** One worker administers history retention on the owning storage executor. */
public final class ChatLogStorageManager implements ServerConfigManager.ConnectionsListener {
    private static final int MIN_GLOBAL_MESSAGES_UPDATE=1024,MIN_SERVER_MESSAGES_UPDATE=128;
    private static final long DAY=86400000L,HOUR=3600000L,QUOTA_INTERVAL=15*60_000L;
    private static ChatLogStorageManager instance;
    public static synchronized ChatLogStorageManager getInstance(Context context) {
        if(instance==null)instance=new ChatLogStorageManager(context);
        return instance;
    }
    private final Context context;
    private final ServerConnectionManager connections;
    private final Executor worker=new PoolSerialExecutor();
    private final Map<UUID,Long> lastMaintenance=new HashMap<>();
    private final Map<UUID,Long> lastQuotaCheck=new HashMap<>();
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final long startupUntil=android.os.SystemClock.elapsedRealtime()+60_000L;
    private int messageCounter;
    private final Set<UUID> pendingUpdates=new HashSet<>();
    private boolean globalPending;

    public ChatLogStorageManager(Context context) {
        this.context=context.getApplicationContext();
        connections=ServerConnectionManager.getInstance(context);
        ServerConfigManager.getInstance(context).addListener(this);
        timer.postDelayed(()->requestUpdate(null),60_000L);
        timer.postDelayed(new Runnable() {
            @Override public void run() {
                requestUpdate(null);
                timer.postDelayed(this,HOUR);
            }
        },HOUR);
    }

    public synchronized void requestUpdate(UUID server) {
        if(globalPending||android.os.SystemClock.elapsedRealtime()<startupUntil)return;
        if(server==null)globalPending=true;
        else if(!pendingUpdates.add(server))return;
        requestUpdate(server,()->{
            synchronized(this) {
                if(server==null)globalPending=false;
                else pendingUpdates.remove(server);
            }
        });
    }
    public void requestUpdate(UUID server,Runnable callback) {
        worker.execute(()->{
            try {performUpdate(server);}
            catch(Exception e) {Log.w("ChatLogStorage","History maintenance deferred",e);}
            finally {callback.run();}
        });
    }

    /** Settings or manual deletion should not wait for the next daily pass. */
    public void refreshAfterPrivateHistoryChange() {
        worker.execute(()->{
            lastMaintenance.clear();
            lastQuotaCheck.clear();
            try {performUpdate(null);}
            catch(Exception e) {Log.w("ChatLogStorage","History refresh deferred",e);}
        });
    }

    private void performUpdate(UUID only) throws Exception {
        try (io.mrarm.irc.config.RestoreSafety.Maintenance lease =
                     io.mrarm.irc.config.RestoreSafety.tryMaintenance(context)) {
            if (lease == null) return;
            performUpdateLocked(only);
        }
    }

    private void performUpdateLocked(UUID only) throws Exception {
        Map<UUID,String> servers=PrivateHistoryManager.servers(context);
        long now=System.currentTimeMillis();
        for(UUID server:servers.keySet()) {
            if(only!=null&&!only.equals(server))continue;
            Long last=lastMaintenance.get(server);
            if(last==null||now<last||now-last>=DAY)try {
                PrivateHistoryManager.maintainAllHistories(context,server);
                lastMaintenance.put(server,now);
            } catch(Exception e) {Log.w("ChatLogStorage","History retention deferred for "+server,e);}
            long elapsed=android.os.SystemClock.elapsedRealtime();
            Long quota=lastQuotaCheck.get(server);
            if(quota==null||elapsed<quota||elapsed-quota>=QUOTA_INTERVAL)try {
                PrivateHistoryManager.enforceSizeLimits(context,server);
                lastQuotaCheck.put(server,elapsed);
            } catch(Exception e) {Log.w("ChatLogStorage","History size limits deferred for "+server,e);}
        }
        lastMaintenance.keySet().retainAll(servers.keySet());
        lastQuotaCheck.keySet().retainAll(servers.keySet());
        // Also runs when the app is active but no new identities arrive.
        IdentityArchive.get(context).maintain(now,false,connections.getConnections().isEmpty());
        try {PrivateHistoryManager.cleanupExpiredIdentityOwners(context);}
        catch(Exception e) {Log.w("ChatLogStorage","Expired identity PVT cleanup deferred",e);}
    }

    public synchronized void onMessage(ServerConnectionInfo connection) {
        if(++messageCounter>=MIN_GLOBAL_MESSAGES_UPDATE) {
            requestUpdate(null);
            for(ServerConnectionInfo info:connections.getConnections())info.mChatLogStorageUpdateCounter=0;
            messageCounter=0;
        } else if(++connection.mChatLogStorageUpdateCounter>=MIN_SERVER_MESSAGES_UPDATE) {
            requestUpdate(connection.getUUID());
            connection.mChatLogStorageUpdateCounter=0;
        }
    }

    @Override public void onConnectionAdded(ServerConfigData data) {requestUpdate(data.uuid);}
    @Override public void onConnectionUpdated(ServerConfigData data) {requestUpdate(data.uuid);}
    @Override public void onConnectionRemoved(ServerConfigData data) {
        worker.execute(()->{
            lastMaintenance.remove(data.uuid);
            lastQuotaCheck.remove(data.uuid);
            try {
                // A retained directory remains subject to ordinary retention;
                // a missing directory releases all of its pins/protections.
                PrivateHistoryManager.maintainAllHistories(context,data.uuid);
                performUpdate(null);
            } catch(Exception e) {Log.w("ChatLogStorage","Removed server history reconciliation deferred",e);}
        });
    }
}
