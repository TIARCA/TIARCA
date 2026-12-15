package io.mrarm.irc;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi.QuotaSegment;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.config.SettingChangeCallback;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.PrivateHistoryManager;
import io.mrarm.irc.util.PoolSerialExecutor;
import java.io.File;
import java.util.*;
import java.util.concurrent.Executor;

/** One worker administers both types of history. Quotas are soft physical
 * limits: trim old unprotected daily slices, not mixed databases or today's
 * ongoing conversations. Reusable pages do not justify additional deletion.
 * All row changes run on the owning storage executor. */
public final class ChatLogStorageManager implements ServerConfigManager.ConnectionsListener {
    private static final int MIN_GLOBAL_MESSAGES_UPDATE=1024,MIN_SERVER_MESSAGES_UPDATE=128;
    private static final long DAY=86400000L,HOUR=3600000L;
    private static ChatLogStorageManager instance;
    public static synchronized ChatLogStorageManager getInstance(Context context) {
        if(instance==null)instance=new ChatLogStorageManager(context);
        return instance;
    }
    private final Context context;
    private final ServerConnectionManager connections;
    private final ServerConfigManager config;
    private final Executor worker=new PoolSerialExecutor();
    private final Map<UUID,Long> lastMaintenance=new HashMap<>();
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final long startupUntil=android.os.SystemClock.elapsedRealtime()+60_000L;
    private volatile long globalLimit,defaultServerLimit;
    private int messageCounter;
    private final Set<UUID> pendingUpdates=new HashSet<>();
    private boolean globalPending;

    public ChatLogStorageManager(Context context) {
        this.context=context.getApplicationContext();
        connections=ServerConnectionManager.getInstance(context);
        config=ServerConfigManager.getInstance(context);
        SettingsHelper.registerCallbacks(this);
        readLimits();
        config.addListener(this);
        timer.postDelayed(()->requestUpdate(null),60_000L);
        timer.postDelayed(new Runnable() {
            @Override public void run() {
                requestUpdate(null);
                timer.postDelayed(this,HOUR);
            }
        },HOUR);
    }

    @SettingChangeCallback(keys={AppSettings.PREF_STORAGE_LIMIT_GLOBAL,AppSettings.PREF_STORAGE_LIMIT_SERVER})
    private void readLimits() {
        globalLimit=AppSettings.getStorageLimitGlobal();
        defaultServerLimit=AppSettings.getStorageLimitServer();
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
        readLimits();
        try {PrivateHistoryManager.initializeAccountPins(context);}
        catch(Exception e) {Log.w("ChatLogStorage","Account inventory incomplete",e);}
        Map<UUID,String> servers=PrivateHistoryManager.servers(context);
        long now=System.currentTimeMillis();
        for(UUID server:servers.keySet()) {
            if(only!=null&&!only.equals(server))continue;
            Long last=lastMaintenance.get(server);
            if(last==null||now<last||now-last>=DAY)try {
                PrivateHistoryManager.maintainAllHistories(context,server);
                lastMaintenance.put(server,now);
            } catch(Exception e) {Log.w("ChatLogStorage","History retention deferred for "+server,e);}
        }
        lastMaintenance.keySet().retainAll(servers.keySet());
        // Also runs when the app is active but no new identities arrive.
        IdentityArchive.get(context).maintain(now,false,connections.getConnections().isEmpty());
        Map<UUID,Long> limits=new HashMap<>();
        for(ServerConfigData server:config.getServers())
            limits.put(server.uuid,server.storageLimit==0L?defaultServerLimit:server.storageLimit);
        for(Map.Entry<UUID,String> server:servers.entrySet()) {
            if(only!=null&&!only.equals(server.getKey()))continue;
            long limit=limits.getOrDefault(server.getKey(),defaultServerLimit);
            if(limit>=0&&bytes(server.getKey())>limit)
                enforceQuota(Collections.singletonMap(server.getKey(),server.getValue()),limit);
        }
        if(globalLimit>=0&&bytes(servers.keySet())>globalLimit)enforceQuota(servers,globalLimit);
    }

    private long bytes(UUID server) {
        File dir=config.getServerChatLogDir(server);
        File[] files=dir.listFiles();
        if(files==null) {
            if(dir.exists())throw new IllegalStateException("Unreadable chat log directory");
            return 0;
        }
        long size=0;
        for(File f:files)if(f.isFile()&&f.getName().startsWith("messages-")
                &&(f.getName().endsWith(".db")||f.getName().endsWith(".db-wal")
                ||f.getName().endsWith(".db-shm")||f.getName().endsWith(".db-journal")))
            size+=f.length();
        return size;
    }
    private long bytes(Collection<UUID> servers) {
        long size=0;for(UUID server:servers)size+=bytes(server);return size;
    }

    private static final class Candidate {
        final UUID server;
        final QuotaSegment segment;
        Candidate(UUID server,QuotaSegment segment){this.server=server;this.segment=segment;}
    }

    private long occupiedBytes(Collection<UUID> servers) throws Exception {
        long size=0;
        for(UUID server:servers)size+=PrivateHistoryManager.occupiedBytes(context,server);
        return size;
    }

    private void enforceQuota(Map<UUID,String> servers,long limit) throws Exception {
        // A physical file may remain large until the agreed VACUUM threshold.
        // Never delete additional history just to eliminate reusable free pages.
        if(occupiedBytes(servers.keySet())<=limit)return;
        List<Candidate> candidates=new ArrayList<>();
        for(UUID server:servers.keySet())
            for(QuotaSegment segment:PrivateHistoryManager.quotaSegments(context,server))
                candidates.add(new Candidate(server,segment));
        candidates.sort(Comparator.comparingLong((Candidate c)->c.segment.day)
                .thenComparingLong(c->c.segment.lastMessage)
                .thenComparing(c->c.server.toString()).thenComparing(c->c.segment.owner));
        // Freshly measure after building the candidates and after every
        // destructive batch. Reuse only within this loop's non-I/O planning;
        // never infer SQLite occupied bytes from the logical slice estimates.
        long remaining=occupiedBytes(servers.keySet())-limit;
        int position=0;
        while(position<candidates.size()) {
            long excess=remaining;
            if(excess<=0)return;
            Map<UUID,List<QuotaSegment>> batch=new LinkedHashMap<>();
            long estimated=0;
            do {
                Candidate candidate=candidates.get(position++);
                batch.computeIfAbsent(candidate.server,k->new ArrayList<>()).add(candidate.segment);
                estimated+=Math.max(1,candidate.segment.bytes);
            } while(position<candidates.size()&&estimated<excess);
            for(Map.Entry<UUID,List<QuotaSegment>> entry:batch.entrySet()) {
                if(remaining<=0)return;
                PrivateHistoryManager.deleteQuotaSegments(context,entry.getKey(),entry.getValue());
                remaining=occupiedBytes(servers.keySet())-limit;
            }
        }
        if(remaining>0)Log.i("ChatLogStorage","Soft quota exceeded by "+remaining+" bytes; protected/current-day data or SQLite overhead retained");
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
            try {
                // A retained directory remains subject to ordinary retention;
                // a missing directory releases all of its pins/protections.
                PrivateHistoryManager.maintainAllHistories(context,data.uuid);
                performUpdate(null);
            } catch(Exception e) {Log.w("ChatLogStorage","Removed server history reconciliation deferred",e);}
        });
    }
}
