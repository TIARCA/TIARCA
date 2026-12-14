package io.mrarm.irc.config;

import android.content.Context;
import android.util.Log;
import android.util.AtomicFile;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.util.DiagnosticLog;

public class ServerConfigManager {

    private static ServerConfigManager mInstance;

    private static final String TAG = "ServerConfigManager";

    private static final String SERVERS_PATH = "servers";
    private static final String SERVER_FILE_PREFIX = "server-";
    private static final String SERVER_FILE_SUFFIX = ".json";
    private static final String SERVER_ORDER_FILENAME = "server_order.json";
    private static final String SERVER_CERTS_FILE_PREFIX = "server-certs-";
    private static final String SERVER_CERTS_FILE_SUFFIX = ".jks";
    private static final String SERVER_LOGS_PATH = "chat-logs";
    private static final String SERVER_MISC_DATA_FILENAME = "misc-data.db";
    private static final String BUNDLED_SERVERS_PREFS = "bundled_servers";
    private static final String BUNDLED_SERVERS_INITIALIZED = "initialized_v1";

    public static synchronized ServerConfigManager getInstance(Context context) {
        if (mInstance == null)
            mInstance = new ServerConfigManager(context.getApplicationContext());
        return mInstance;
    }

    public static synchronized void destroyInstance() {
        DiagnosticLog.d("CONFIG", () -> "ServerConfigManager instance destroyed");
        mInstance = null;
    }

    private final File mServersPath;
    private final File mServerLogsPath;
    private final File mFallbackServerLogsPath;

    private final Context mContext;
    private final List<ServerConfigData> mServers = new ArrayList<>();
    private final Map<UUID, ServerConfigData> mServersMap = new HashMap<>();
    private final List<ConnectionsListener> mListeners = new ArrayList<>();
    private final Object mIOLock = new Object();

    public ServerConfigManager(Context context) {
        mContext = context.getApplicationContext();
        mServersPath = new File(mContext.getFilesDir(), SERVERS_PATH);
        File externalFilesDir = mContext.getExternalFilesDir(null);
        mFallbackServerLogsPath = new File(mContext.getFilesDir(), SERVER_LOGS_PATH);
        mServerLogsPath = externalFilesDir != null ? new File(externalFilesDir, SERVER_LOGS_PATH)
                : mFallbackServerLogsPath;
        mServerLogsPath.mkdirs();

        DiagnosticLog.i(mContext, "CONFIG", () ->
                "Server configuration manager initializing externalFilesAvailable=" +
                        (externalFilesDir != null));
        if (externalFilesDir != null && mFallbackServerLogsPath.exists()) {
            DiagnosticLog.i(mContext, "CONFIG", () -> "Migrating legacy chat-log storage");
            try {
                if (LegacyLogMigration.migrate(mFallbackServerLogsPath, mServerLogsPath)) {
                    DiagnosticLog.i(mContext, "CONFIG", () -> "Legacy chat-log migration completed");
                } else {
                    Log.w(TAG, "Conflicting legacy chat logs retained in internal storage");
                    DiagnosticLog.i(mContext, "CONFIG", () ->
                            "Legacy chat-log migration incomplete: conflicting histories retained");
                }
            } catch (IOException error) {
                Log.w(TAG, "Legacy chat-log migration incomplete; remaining source retained", error);
                DiagnosticLog.e(mContext, "CONFIG", () -> "Legacy chat-log migration incomplete", error);
            }
        }

        loadServers();
        initializeBundledServers();
        DiagnosticLog.i(mContext, "CONFIG", () ->
                "Server configuration manager ready serverCount=" + mServers.size());
    }

    /**
     * Adds public starter configurations only once and only when the user has no servers yet.
     * Existing installations and restored backups remain authoritative.
     */
    private void initializeBundledServers() {
        if (mContext.getSharedPreferences(BUNDLED_SERVERS_PREFS, Context.MODE_PRIVATE)
                .getBoolean(BUNDLED_SERVERS_INITIALIZED, false)) {
            DiagnosticLog.d(mContext, "CONFIG", () -> "Bundled server initialization already done");
            return;
        }

        if (mServers.isEmpty()) {
            DiagnosticLog.i(mContext, "CONFIG", () ->
                    "No saved servers found; creating bundled starter server");
            ServerConfigData simosnap = new ServerConfigData();
            simosnap.name = "Simosnap";
            simosnap.uuid = UUID.nameUUIDFromBytes(
                    "bundled-server:simosnap".getBytes(Charset.forName("UTF-8")));
            simosnap.address = "irc.simosnap.org";
            simosnap.port = 6697;
            simosnap.ssl = true;
            simosnap.charset = "UTF-8";
            simosnap.rejoinChannels = true;
            simosnap.hideJoinPartMessages = true;
            try {
                saveServer(simosnap);
            } catch (IOException e) {
                Log.e(TAG, "Failed to create bundled Simosnap server", e);
                DiagnosticLog.e(mContext, "CONFIG", () ->
                        "Bundled starter server creation failed", e);
                return;
            }
        }

        mContext.getSharedPreferences(BUNDLED_SERVERS_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(BUNDLED_SERVERS_INITIALIZED, true).apply();
        DiagnosticLog.d(mContext, "CONFIG", () -> "Bundled server initialization marked complete");
    }

    // NOTE: This is not synchronized; don't call it outside of the constructor
    private void loadServers() {
        File[] files = mServersPath.listFiles();
        if (files == null) {
            DiagnosticLog.d(mContext, "CONFIG", () -> "Server configuration directory is empty");
            return;
        }
        int loadedCount = 0;
        int failedCount = 0;
        // AtomicFile can leave a legacy .bak without its base after interruption.
        // Discover the committed base by name; .new alone is not committed data.
        Set<String> names = new LinkedHashSet<>();
        for (File file : files) {
            if (!file.isFile()) continue;
            String name = file.getName();
            if (name.endsWith(".bak")) name = name.substring(0, name.length() - 4);
            if (name.startsWith(SERVER_FILE_PREFIX) && name.endsWith(SERVER_FILE_SUFFIX))
                names.add(name);
        }
        for (String name : names) {
            File f = new File(mServersPath, name);
            try (BufferedReader reader = openAtomicReader(f)) {
                ServerConfigData data = SettingsHelper.getGson().fromJson(reader, ServerConfigData.class);
                if (data == null || data.uuid == null || !name.equals(SERVER_FILE_PREFIX + data.uuid + SERVER_FILE_SUFFIX))
                    throw new IOException("Invalid server configuration identity");
                data.migrateLegacyProperties(ChatSettings.shouldHideJoinPartMessages());
                // Validate before publishing a configuration in the live inventory.
                data.getConnectionAddresses();
                mServers.add(data);
                mServersMap.put(data.uuid, data);
                loadedCount++;
                final String serverId = diagnosticId(data.uuid);
                final int addressCount = data.getConnectionAddresses().size();
                final boolean ssl = data.ssl;
                final int port = data.port;
                final String authMode = data.authMode == null ? "none" : data.authMode;
                DiagnosticLog.d(mContext, "CONFIG", () ->
                        serverId + " loaded ssl=" + ssl + ", port=" + port +
                                ", addresses=" + addressCount + ", authMode=" + authMode);
            } catch (Exception e) {
                Log.e(TAG, "Failed to load server data");
                e.printStackTrace();
                failedCount++;
                DiagnosticLog.e(mContext, "CONFIG", () ->
                        "Loading one server configuration failed", e);
            }
        }
        final int finalLoadedCount = loadedCount;
        final int finalFailedCount = failedCount;
        DiagnosticLog.i(mContext, "CONFIG", () ->
                "Server configurations loaded count=" + finalLoadedCount +
                        ", failed=" + finalFailedCount);
        List<UUID> savedOrder = loadSavedServerOrder();
        if (savedOrder != null && !savedOrder.isEmpty()) {
            applyServerOrder(savedOrder);
            DiagnosticLog.d(mContext, "CONFIG", () ->
                    "Saved server order applied entries=" + savedOrder.size());
        }
    }

    private static BufferedReader openAtomicReader(File file) throws IOException {
        return new BufferedReader(new InputStreamReader(new AtomicFile(file).openRead(), StandardCharsets.UTF_8));
    }

    private List<UUID> loadSavedServerOrder() {
        File file = new File(mServersPath, SERVER_ORDER_FILENAME);
        if (!BackupManager.hasCommittedFile(file))
            return null;
        try (BufferedReader reader = openAtomicReader(file)) {
            ServerOrderData orderData = SettingsHelper.getGson().fromJson(reader, ServerOrderData.class);
            if (orderData != null && orderData.order != null) {
                List<UUID> uuids = new ArrayList<>();
                int invalid = 0;
                for (String idStr : orderData.order) {
                    try {
                        if (idStr == null) {
                            invalid++;
                            continue;
                        }
                        uuids.add(UUID.fromString(idStr));
                    } catch (IllegalArgumentException ignored) {
                        invalid++;
                    }
                }
                final int count = uuids.size();
                final int invalidCount = invalid;
                DiagnosticLog.d(mContext, "CONFIG", () ->
                        "Saved server order loaded entries=" + count + ", invalid=" + invalidCount);
                return uuids;
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to load server order data", e);
            DiagnosticLog.e(mContext, "CONFIG", () -> "Loading server order failed", e);
        }
        return null;
    }

    private List<ServerConfigData> orderedServers(List<UUID> order) {
        List<ServerConfigData> ordered = new ArrayList<>();
        Set<UUID> seen = new LinkedHashSet<>();
        for (UUID uuid : order) {
            ServerConfigData data = mServersMap.get(uuid);
            if (data != null && seen.add(uuid))
                ordered.add(data);
        }
        for (ServerConfigData data : mServers) {
            if (seen.add(data.uuid))
                ordered.add(data);
        }
        return ordered;
    }

    private void applyServerOrder(List<UUID> order) {
        List<ServerConfigData> ordered = orderedServers(order);
        mServers.clear();
        mServers.addAll(ordered);
    }

    public void saveServerOrder(List<UUID> newOrder) throws IOException {
        DiagnosticLog.i(mContext, "CONFIG", () ->
                "Saving server order requested entries=" + (newOrder == null ? 0 : newOrder.size()));
        try {
            applyAndPersistServerOrder(newOrder);
        } catch (IOException e) {
            DiagnosticLog.e(mContext, "CONFIG", () -> "Persisting server order failed", e);
            throw e;
        }
        synchronized (mListeners) {
            for (ConnectionsListener listener : mListeners)
                listener.onServerOrderChanged();
        }
        ServerConnectionManager.getInstance(mContext).reorderConnections();
        DiagnosticLog.i(mContext, "CONFIG", () -> "Server order saved successfully");
    }

    /** Restore the saved order without triggering live connection/autoconnect updates. */
    synchronized void applyAndPersistServerOrder(List<UUID> order) throws IOException {
        List<ServerConfigData> replacement = orderedServers(order);
        persistServerOrder(replacement);
        mServers.clear();
        mServers.addAll(replacement);
    }

    public synchronized void persistServerOrder() throws IOException {
        persistServerOrder(mServers);
    }

    private void persistServerOrder(List<ServerConfigData> ordered) throws IOException {
        List<String> orderStr = new ArrayList<>();
        for (ServerConfigData data : ordered)
            orderStr.add(data.uuid.toString());
        synchronized (mIOLock) {
            mServersPath.mkdirs();
            ServerOrderData orderData = new ServerOrderData();
            orderData.order = orderStr;
            BackupManager.writeAtomic(new File(mServersPath, SERVER_ORDER_FILENAME),
                    SettingsHelper.getGson().toJson(orderData).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        DiagnosticLog.d(mContext, "CONFIG", () ->
                "Server order persisted entries=" + orderStr.size());
    }

    public List<ServerConfigData> getServers() {
        synchronized (this) {
            return new ArrayList<>(mServers);
        }
    }

    public ServerConfigData findServer(UUID uuid) {
        synchronized (this) {
            return mServersMap.get(uuid);
        }
    }

    public void saveServer(ServerConfigData data) throws IOException {
        saveServer(data, true);
    }

    /**
     * Persists configuration that does not alter IRC connection parameters.
     * This deliberately avoids broadcasting a connection update to listeners.
     */
    public void saveServerConfiguration(ServerConfigData data) throws IOException {
        saveServer(data, false);
    }

    private void saveServer(ServerConfigData data, boolean notifyListeners) throws IOException {
        final String serverId = diagnosticId(data == null ? null : data.uuid);
        final boolean ssl = data != null && data.ssl;
        final int port = data == null ? -1 : data.port;
        final int addressCount = data == null ? 0 : data.getConnectionAddresses().size();
        final String authMode = data == null || data.authMode == null ? "none" : data.authMode;
        DiagnosticLog.i(mContext, "CONFIG", () ->
                serverId + " save requested notifyListeners=" + notifyListeners +
                        ", ssl=" + ssl + ", port=" + port + ", addresses=" + addressCount +
                        ", authMode=" + authMode);
        boolean existed = false;
        synchronized (this) {
            // Complete the file replacement before updating the live map.
            synchronized (mIOLock) {
                if (!mServersPath.isDirectory() && !mServersPath.mkdirs())
                    throw new IOException("Unable to create server configuration directory");
                BackupManager.writeAtomic(new File(mServersPath, SERVER_FILE_PREFIX + data.uuid +
                        SERVER_FILE_SUFFIX), SettingsHelper.getGson().toJson(data)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            if (mServersMap.containsKey(data.uuid)) {
                existed = true;
                int index = mServers.indexOf(mServersMap.get(data.uuid));
                if (index != -1) {
                    mServers.set(index, data);
                } else {
                    mServers.add(data);
                }
            } else {
                mServers.add(data);
            }
            mServersMap.put(data.uuid, data);
        }
        try {
            File orderFile = new File(mServersPath, SERVER_ORDER_FILENAME);
            // Updating an existing configuration (including frequent MONITOR
            // changes) does not change order and must not rewrite this file.
            if (!existed && BackupManager.hasCommittedFile(orderFile)) {
                persistServerOrder();
            }
         } catch (IOException e) {
            DiagnosticLog.e(mContext, "CONFIG", () -> serverId + " save failed", e);
            throw e;
        }
        final boolean wasExisting = existed;
        DiagnosticLog.i(mContext, "CONFIG", () ->
                serverId + " saved existed=" + wasExisting +
                        ", notifyListeners=" + notifyListeners);
        if (!notifyListeners)
            return;
        synchronized (mListeners) {
            if (existed) {
                for (ConnectionsListener listener : mListeners)
                    listener.onConnectionUpdated(data);
            } else {
                for (ConnectionsListener listener : mListeners)
                    listener.onConnectionAdded(data);
            }
        }
    }

    public void deleteServer(ServerConfigData data, boolean deleteLogs) {
        final String serverId = diagnosticId(data == null ? null : data.uuid);
        DiagnosticLog.i(mContext, "CONFIG", () ->
                serverId + " delete requested deleteLogs=" + deleteLogs);
        ServerConnectionManager.getInstance(mContext).killDisconnectingConnection(data.uuid);
        synchronized (this) {
            mServers.remove(data);
            mServersMap.remove(data.uuid);
        }
        File orderFile = new File(mServersPath, SERVER_ORDER_FILENAME);
        if (BackupManager.hasCommittedFile(orderFile)) {
            if (mServers.isEmpty()) {
                boolean removed = BackupManager.deleteAtomic(orderFile);
                final boolean orderRemoved = removed;
                DiagnosticLog.d(mContext, "CONFIG", () ->
                        "Removed empty server order file success=" + orderRemoved);
            } else {
                try {
                    persistServerOrder();
                } catch (IOException e) {
                    DiagnosticLog.w(mContext, "CONFIG", () ->
                            serverId + " order persistence failed during delete", e);
                }
            }
        }
        synchronized (mIOLock) {
            File file = new File(mServersPath, SERVER_FILE_PREFIX + data.uuid.toString() + SERVER_FILE_SUFFIX);
            boolean configDeleted = BackupManager.deleteAtomic(file);
            boolean certDeleted;
            try {
                // Invalidate any live trust manager as well as deleting all disk sidecars.
                ServerCertificateManager.get(getServerSSLCertsFile(data.uuid)).resetForRestore();
                certDeleted = true;
            } catch (IOException error) {
                certDeleted = false;
                Log.w(TAG, "Unable to remove certificate exception store", error);
            }
            int logFilesDeleted = 0;
            if (deleteLogs) {
                file = getServerChatLogDir(data.uuid);
                if (file.exists()) {
                    File[] files = file.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.delete())
                                logFilesDeleted++;
                        }
                    }
                    file.delete();
                }
            }
            final boolean configRemoved = configDeleted;
            final boolean certRemoved = certDeleted;
            final int deletedLogs = logFilesDeleted;
            DiagnosticLog.d(mContext, "CONFIG", () ->
                    serverId + " files deleted config=" + configRemoved +
                            ", certStore=" + certRemoved + ", logFiles=" + deletedLogs);
        }
        synchronized (mListeners) {
            for (ConnectionsListener listener : mListeners)
                listener.onConnectionRemoved(data);
        }
        NotificationCountStorage.getInstance(mContext).requestRemoveServerCounters(data.uuid);
        DiagnosticLog.i(mContext, "CONFIG", () -> serverId + " delete completed");
    }

    /** A restore must not report success or delete histories if removal failed. */
    void deleteServerForRestore(ServerConfigData data) throws IOException {
        deleteServer(data, false);
        File config = new File(mServersPath, SERVER_FILE_PREFIX + data.uuid + SERVER_FILE_SUFFIX);
        File cert = getServerSSLCertsFile(data.uuid);
        if (hasRemainingAtomicFiles(config) || hasRemainingAtomicFiles(cert))
            throw new IOException("Unable to remove obsolete server configuration");
    }

    private static boolean hasRemainingAtomicFiles(File file) {
        return file.exists() || new File(file.getPath() + ".bak").exists()
                || new File(file.getPath() + ".new").exists();
    }

    public void deleteServer(ServerConfigData data) {
        deleteServer(data, true);
    }

    public void deleteAllServers(boolean deleteLogs) {
        final int count = mServers.size();
        DiagnosticLog.i(mContext, "CONFIG", () ->
                "Deleting all servers count=" + count + ", deleteLogs=" + deleteLogs);
        synchronized (this) {
            while (mServers.size() > 0)
                deleteServer(mServers.get(mServers.size() - 1), deleteLogs);
        }
        File orderFile = new File(mServersPath, SERVER_ORDER_FILENAME);
        if (!BackupManager.deleteAtomic(orderFile))
            Log.w(TAG, "Unable to remove server order");
        DiagnosticLog.i(mContext, "CONFIG", () -> "Delete all servers completed");
    }

    public File getServerSSLCertsFile(UUID uuid) {
        return new File(mServersPath, SERVER_CERTS_FILE_PREFIX + uuid.toString() + SERVER_CERTS_FILE_SUFFIX);
    }

    public File getChatLogDir() {
        return mServerLogsPath;
    }

    public File getServerChatLogDir(UUID uuid) {
        return new File(mServerLogsPath, uuid.toString());
    }

    public File getServerMiscDataFile(UUID uuid) {
        return new File(getServerChatLogDir(uuid), SERVER_MISC_DATA_FILENAME);
    }

    public void addListener(ConnectionsListener listener) {
        synchronized (mListeners) {
            mListeners.add(listener);
        }
    }

    public void removeListener(ConnectionsListener listener) {
        synchronized (mListeners) {
            mListeners.remove(listener);
        }
    }

    private static String diagnosticId(UUID uuid) {
        return DiagnosticLog.pseudonym("server-config", uuid == null ? "unknown" : uuid.toString());
    }

    public interface ConnectionsListener {

        void onConnectionAdded(ServerConfigData data);

        void onConnectionRemoved(ServerConfigData data);

        void onConnectionUpdated(ServerConfigData data);

        default void onServerOrderChanged() {
        }

    }

    public static class ServerOrderData {
        public List<String> order;
    }

}
