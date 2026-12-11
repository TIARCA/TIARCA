package io.mrarm.irc;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Date;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import io.mrarm.chatlib.ChannelListListener;
import io.mrarm.chatlib.ChatApi;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.android.storage.SQLiteMiscStorage;
import io.mrarm.chatlib.android.storage.SQLiteChannelDataStorage;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.IRCConnectionRequest;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.chatlib.irc.cap.SASLCapability;
import io.mrarm.chatlib.irc.cap.SASLOptions;
import io.mrarm.chatlib.irc.filters.ZNCPlaybackMessageFilter;
import io.mrarm.chatlib.irc.handlers.MessageCommandHandler;
import io.mrarm.chatlib.irc.handlers.ModeCommandHandler;
import io.mrarm.chatlib.message.MessageStorageApi;
import io.mrarm.irc.chat.ChatUIData;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.StatusMessageDisplaySettings;
import io.mrarm.irc.config.ServerConfigData;
import io.mrarm.irc.config.ServerConfigManager;
import io.mrarm.irc.util.DiagnosticLog;
import io.mrarm.irc.util.IgnoreListMessageFilter;
import io.mrarm.irc.util.StubMessageStorageApi;
import io.mrarm.irc.util.UserAutoRunCommandHelper;
import io.mrarm.irc.irc.ChannelModeSnapshotHandler;
import io.mrarm.irc.irc.PrivateConversationReconnectReconciler;
import io.mrarm.irc.irc.PrivateAccountReconnectPolicy;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.identity.IdentityRecognition;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.NumericReplyException;
import io.mrarm.chatlib.irc.handlers.WhoisCommandHandler;
import io.mrarm.irc.irc.WhoXAccountHandler;
import io.mrarm.irc.irc.WhowasCommandHandler;
import io.mrarm.irc.irc.MonitoredUsersManager;
import io.mrarm.irc.irc.PrivateQuitCommandHandler;
import io.mrarm.irc.irc.ServiceMessageCommandHandler;
import io.mrarm.irc.irc.SelfKickCommandHandler;
import io.mrarm.chatlib.irc.handlers.KickCommandHandler;

public class ServerConnectionInfo {

    private static Handler mReconnectHandler = new Handler(Looper.getMainLooper());

    private ServerConnectionManager mManager;
    private ServerConfigData mServerConfig;
    private List<String> mChannels;
    private ChatApi mApi;
    private IRCConnectionRequest mConnectionRequest;
    private SASLOptions mSASLOptions;
    private SQLiteMiscStorage mSQLiteMiscStorage;
    private boolean mExpandedInDrawer = true;
    private boolean mConnected = false;
    private boolean mConnecting = false;
    private boolean mDisconnecting = false;
    private boolean mUserDisconnectRequest = false;
    private long mReconnectQueueTime = -1L;
    private NotificationManager.ConnectionManager mNotificationData;
    private UserAutoRunCommandHelper mAutoRunHelper;
    private final List<InfoChangeListener> mInfoListeners = new ArrayList<>();
    private final List<ChannelListChangeListener> mChannelsListeners = new ArrayList<>();
    private int mCurrentReconnectAttempt = -1;
    private final ConnectionDiagnostics mConnectionDiagnostics = new ConnectionDiagnostics();
    private int mActiveAddressIndex = 0;
    /** Number of alternative endpoints tried immediately in the current failover round. */
    private int mEndpointFailoverAttempts = 0;
    int mChatLogStorageUpdateCounter = 0;
    private final ChatUIData mChatUIData = new ChatUIData();
    private final Set<String> mServiceNicks = new LinkedHashSet<>();
    /** Old query nick -> current nick, for stale channel-list callbacks after NICK. */
    private final Map<String, String> mQueryNickAliases = new LinkedHashMap<>();
    /** Private nicks already WHOISed on this transport connection. */
    private final Set<String> mPrivateIdentityLookups = new LinkedHashSet<>();
    private volatile long mPrivateTransportEpoch;
    // Serialize the small number of private binding writes and reconnect reads.
    private static final java.util.concurrent.ExecutorService PRIVATE_IDENTITY_WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread thread=new Thread(r,"PrivateIdentity");
                thread.setDaemon(true);
                return thread;
            });
    private static final class PrivateLiveEvidence {
        final String ident,host;
        final long generation;
        String account;
        boolean whoisStarted;
        Boolean unusedHistory;
        long lastRecordAt;
        PrivateLiveEvidence(String ident,String host,long generation) {
            this.ident=ident;this.host=host;this.generation=generation;
        }
    }
    private final Map<String,PrivateLiveEvidence> mPrivateObservedAccounts=new LinkedHashMap<>();
    private final Set<String> mPrivatePendingNickMoves=new LinkedHashSet<>();
    private final MonitoredUsersManager mMonitoredUsers;
    private final MonitoredUsersNotificationManager mMonitoredUsersNotifications;
    private final android.os.Handler mPrivatePresenceHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Map<String, Runnable> mPendingPrivateOffline = new LinkedHashMap<>();

    public ServerConnectionInfo(ServerConnectionManager manager, ServerConfigData config,
                                IRCConnectionRequest connectionRequest, SASLOptions saslOptions,
                                List<String> joinChannels) {
        mManager = manager;
        mServerConfig = config;
        mConnectionRequest = connectionRequest;
        mSASLOptions = saslOptions;
        mNotificationData = new NotificationManager.ConnectionManager(this);
        mMonitoredUsers = new MonitoredUsersManager(config, () ->
                ServerConfigManager.getInstance(mManager.getContext()).saveServerConfiguration(mServerConfig));
        mMonitoredUsersNotifications = new MonitoredUsersNotificationManager(mManager.getContext(), this);
        mMonitoredUsers.addListener(mMonitoredUsersNotifications);
        mMonitoredUsers.setPrivatePresenceListener(this::onPassivePrivateOffline);
        mChannels = joinChannels;
        if (mChannels != null)
            Collections.sort(mChannels, String::compareToIgnoreCase);
    }

    private void setApi(ChatApi api) {
        synchronized (this) {
            mApi = api;
            api.getJoinedChannelList((List<String> channels) -> {
                setChannels(channels);
            }, null);
            api.subscribeChannelList(new ChannelListListener() {
                @Override
                public void onChannelListChanged(List<String> list) {
                    setChannels(list);
                }

                @Override
                public void onChannelJoined(String s) {
                }

                @Override
                public void onChannelLeft(String s) {
                }
            }, null, null);
            mChatUIData.attachToConnection(api);
        }
    }

    public ServerConnectionManager getConnectionManager() {
        return mManager;
    }

    public void connect() {
        synchronized (this) {
            if (mDisconnecting)
                throw new RuntimeException("Trying to connect with mDisconnecting set");
            if (mConnected || mConnecting)
                return;
            mConnecting = true;
            mPrivateTransportEpoch++;
            mPrivateObservedAccounts.clear();
            mPrivatePendingNickMoves.clear();
            mUserDisconnectRequest = false;
            mReconnectQueueTime = -1L;
        }
        Log.i("ServerConnectionInfo", "Connecting...");

        List<String> fallbackAddresses = mServerConfig.getConnectionAddresses();
        if (!fallbackAddresses.isEmpty()) {
            mActiveAddressIndex = mActiveAddressIndex % fallbackAddresses.size();
            String activeAddress = fallbackAddresses.get(mActiveAddressIndex);
            Log.i("ServerConnectionInfo", "Trying endpoint " + (mActiveAddressIndex + 1) +
                    "/" + fallbackAddresses.size() + ": " + activeAddress);
            mConnectionRequest.setServerAddress(activeAddress, mServerConfig.port);
        }

        IRCConnection connection = null;
        boolean createdNewConnection = false;
        if (mApi == null || !(mApi instanceof IRCConnection)) {
            connection = new IRCConnection();
            ServerConfigManager configManager = ServerConfigManager.getInstance(mManager.getContext());
            connection.getServerConnectionData().setMessageStorageApi(new SQLiteMessageStorageApi(configManager.getServerChatLogDir(getUUID())));
            mSQLiteMiscStorage = new SQLiteMiscStorage(configManager.getServerMiscDataFile(getUUID()));
            connection.getServerConnectionData().setChannelDataStorage(new SQLiteChannelDataStorage(mSQLiteMiscStorage));
            connection.getServerConnectionData().getMessageFilterList().addMessageFilter(new IgnoreListMessageFilter(mServerConfig));
            if (mSASLOptions != null)
                connection.getServerConnectionData().getCapabilityManager().registerCapability(
                        new SASLCapability(mSASLOptions));
            connection.getServerConnectionData().getMessageFilterList().addMessageFilter(
                    new ZNCPlaybackMessageFilter(connection.getServerConnectionData()));
            MessageCommandHandler messageHandler = connection.getServerConnectionData()
                    .getCommandHandlerList().getHandler(MessageCommandHandler.class);
            connection.getServerConnectionData().setSeparateStatusMessageTargetsSupplier(
                    () -> StatusMessageDisplaySettings.isSeparate(
                            getConnectionManager().getContext()));
            DCCManager dccManager = DCCManager.getInstance(getConnectionManager().getContext());
            messageHandler.setDCCServerManager(dccManager.getServer());
            messageHandler.setDCCClientManager(dccManager.createClient(this));
            final String diagnosticServerId =
                    DiagnosticLog.pseudonym("server", getUUID().toString());
            messageHandler.setCtcpCommandObserver((ctcpCommand, notice) ->
                    DiagnosticLog.d(mManager.getContext(), "IRC", () ->
                            diagnosticServerId + " CTCP received command=" + ctcpCommand +
                                    ", notice=" + notice));
            messageHandler.setCtcpVersionReply(mManager.getContext()
                    .getString(R.string.app_name), BuildConfig.VERSION_NAME, "Android");
            connection.getServerConnectionData().getCommandHandlerList()
                    .unregisterHandler(messageHandler);
            connection.getServerConnectionData().getCommandHandlerList()
                    .registerHandler(new ServiceMessageCommandHandler(messageHandler, this));
            KickCommandHandler kickHandler = connection.getServerConnectionData()
                    .getCommandHandlerList().getHandler(KickCommandHandler.class);
            if (kickHandler != null) {
                connection.getServerConnectionData().getCommandHandlerList()
                        .unregisterHandler(kickHandler);
                connection.getServerConnectionData().getCommandHandlerList()
                        .registerHandler(new SelfKickCommandHandler(kickHandler));
            }
            ServerConnectionData monitoredConnectionData = connection.getServerConnectionData();
            // WHOWAS must be installed before the network thread starts so replies are
            // structured regardless of whether the command came from the menu or /WHOWAS.
            WhowasCommandHandler.getOrInstall(monitoredConnectionData).setCallerIdListener(
                    nick -> NotificationManager.getInstance().processCallerIdRequest(this, nick));
            connection.getUserInfoApi().subscribeNickChanges((info, oldNick, newNick) -> {
                renameServiceNick(oldNick, newNick);
                if(IdentityArchiveSettings.isEnabled(mManager.getContext()))
                    followVerifiedLiveNickChange(monitoredConnectionData,oldNick,newNick);
                else renamePrivateConversation(oldNick, newNick);
                rememberPrivateConversationNickChange(oldNick, newNick);
                mMonitoredUsers.onNickChanged(monitoredConnectionData, oldNick, newNick);
            }, null, null);
            monitoredConnectionData.getCommandHandlerList().registerHandler(mMonitoredUsers);
            io.mrarm.chatlib.irc.handlers.QuitCommandHandler defaultQuit =
                    monitoredConnectionData.getCommandHandlerList().getHandler(
                            io.mrarm.chatlib.irc.handlers.QuitCommandHandler.class);
            if (defaultQuit != null) {
                monitoredConnectionData.getCommandHandlerList().unregisterHandler(defaultQuit);
                monitoredConnectionData.getCommandHandlerList().registerHandler(
                        new PrivateQuitCommandHandler(defaultQuit, this));
            }
            // Install the channel-mode snapshot wrapper before the network thread starts.
            // CommandHandlerList accepts only one handler per command, so registering it
            // later from the dialog would collide with ModeCommandHandler on numeric 324.
            ModeCommandHandler modeHandler = connection.getServerConnectionData()
                    .getCommandHandlerList().getHandler(ModeCommandHandler.class);
            if (modeHandler != null) {
                connection.getServerConnectionData().getCommandHandlerList()
                        .unregisterHandler(modeHandler);
                connection.getServerConnectionData().getCommandHandlerList()
                        .registerHandler(new ChannelModeSnapshotHandler(modeHandler));
            }
            if (mServerConfig.address != null &&
                    mServerConfig.address.toLowerCase(java.util.Locale.ROOT)
                            .contains("simosnap")) {
                connection.getServerConnectionData().getCommandHandlerList()
                        .registerHandler(new WhoXAccountHandler());
            }
            connection.addDisconnectListener((IRCConnection conn, Exception reason) -> {
                Log.w("ServerConnectionInfo", "IRC transport disconnected: " +
                        reason.getClass().getSimpleName() + ": " + reason.getMessage());
                notifyDisconnected(conn, reason);
            });
            createdNewConnection = true;
        } else {
            connection = (IRCConnection) mApi;
        }

        IRCConnection fConnection = connection;
        // A new observer captures the actual endpoint for this transport attempt,
        // including fallback endpoints. It never uses the editable network label.
        connection.getServerConnectionData().setPassiveIdentityObserver(
                io.mrarm.irc.identity.IdentityCollector.forEndpoint(mManager.getContext(),
                        mConnectionRequest.getServerIP(), mConnectionRequest.getServerPort()));

        List<String> rejoinChannels = getChannels();

        recordConnectionEvent(connection, "attempt",
                mManager.getContext().getString(R.string.connection_event_attempt,
                        connectionEndpoint()), null);
        connection.connect(mConnectionRequest, (Void v) -> {
            synchronized (this) {
                mConnecting = false;
                setConnected(true);
                mCurrentReconnectAttempt = 0;
                mEndpointFailoverAttempts = 0;
                mConnectionDiagnostics.clear();
                recordConnectionEvent(fConnection, "connected",
                        mManager.getContext().getString(R.string.connection_event_connected,
                                connectionEndpoint()), null);
                mMonitoredUsers.synchronize(fConnection.getServerConnectionData());

                if (mServerConfig.execCommandsConnected != null) {
                    if (mAutoRunHelper == null)
                        mAutoRunHelper = new UserAutoRunCommandHelper(this);
                    mAutoRunHelper.executeUserCommands(mServerConfig.execCommandsConnected);
                }
            }

            List<String> joinChannels = new ArrayList<>();
            if (mServerConfig.autojoinChannels != null)
                joinChannels.addAll(mServerConfig.autojoinChannels);
            if (rejoinChannels != null && mServerConfig.rejoinChannels)
                joinChannels.addAll(rejoinChannels);
            if (joinChannels.size() > 0) {
                fConnection.joinChannels(joinChannels, ignored -> {
                    capturePrivateConversationIdentities(rejoinChannels);
                    reconcilePrivateConversationsAfterReconnect(
                            fConnection, rejoinChannels, joinChannels);
                }, null);
            } else {
                capturePrivateConversationIdentities(rejoinChannels);
                reconcilePrivateConversationsAfterReconnect(
                        fConnection, rejoinChannels, joinChannels);
            }

        }, (Exception e) -> {
            if (ConnectionDiagnostics.classify(e) == ConnectionDiagnostics.Failure.CERTIFICATE_REJECTED) {
                Log.d("ServerConnectionInfo", "User rejected the certificate");
                synchronized (this) {
                    mUserDisconnectRequest = true;
                }
            }
            notifyDisconnected(fConnection, e);
        });

        if (createdNewConnection) {
            setApi(connection);
        }
    }

    private void disconnect(boolean userExecutedQuit) {
        synchronized (this) {
            mUserDisconnectRequest = true;
            mConnectionDiagnostics.clear();
            mReconnectHandler.removeCallbacks(mReconnectRunnable);
            if (!isConnected() && isConnecting()) {
                mConnecting = false;
                mDisconnecting = true;
                Thread disconnectThread = new Thread(() -> forceDisconnectSafely());
                disconnectThread.setName("Disconnect Thread");
                disconnectThread.start();
            } else if (isConnected()) {
                mDisconnecting = true;
                String message = AppSettings.getDefaultQuitMessage();
                if (userExecutedQuit) {
                    try {
                        ((IRCConnection) mApi).disconnect(null, null);
                    } catch (RuntimeException e) {
                        Log.w("ServerConnectionInfo", "Disconnect failed", e);
                        notifyFullyDisconnected();
                    }
                } else {
                    mApi.quit(message, null, (Exception e) -> {
                        forceDisconnectSafely();
                    });
                }
            } else {
                notifyFullyDisconnected();
            }
        }
    }

    private void forceDisconnectSafely() {
        ChatApi api = getApiInstance();
        if (!(api instanceof IRCConnection)) {
            notifyFullyDisconnected();
            return;
        }
        try {
            ((IRCConnection) api).disconnect(true);
        } catch (RuntimeException e) {
            // chatlib 0.3.3 can race with its connect thread and try to close a null socket.
            // Treat that state as already disconnected instead of crashing the process.
            Log.w("ServerConnectionInfo", "Forced disconnect failed", e);
            notifyFullyDisconnected();
        }
    }

    public void disconnect() {
        disconnect(false);
    }

    public void notifyUserExecutedQuit() {
        disconnect(true);
    }

    private String connectionEndpoint() {
        return mConnectionRequest.getServerIP() + ":" + mConnectionRequest.getServerPort();
    }

    /** Local server-tab events are always available; exported diagnostics remain opt-in.
     * Never copy arbitrary exception messages, IRC lines, or credentials into the exported log.
     */
    private void recordConnectionEvent(IRCConnection connection, String event,
                                       String message, Exception error) {
        String endpoint = connectionEndpoint();
        String serverId = DiagnosticLog.pseudonym("server", getUUID().toString());
        String endpointId = DiagnosticLog.pseudonym("endpoint", endpoint);
        String diagnostic = serverId + " " + endpointId + " " + event
                + " tls=" + mConnectionRequest.isUsingSSL();
        if (error == null)
            DiagnosticLog.i(mManager.getContext(), "CONNECTION", () -> diagnostic);
        else
            DiagnosticLog.w(mManager.getContext(), "CONNECTION", () -> diagnostic, error);
        if (mConnectionDiagnostics.shouldShow(endpoint, event, android.os.SystemClock.elapsedRealtime()))
            connection.getServerConnectionData().getServerStatusData().addMessage(
                    new StatusMessageInfo(null, new Date(), StatusMessageInfo.MessageType.CONNECTION_EVENT,
                            message));
    }

    private void notifyDisconnected(IRCConnection connection, Exception reason) {
        mPrivatePresenceHandler.post(() -> {
            for (Runnable task : mPendingPrivateOffline.values())
                mPrivatePresenceHandler.removeCallbacks(task);
            mPendingPrivateOffline.clear();
        });
        mMonitoredUsers.onDisconnected();
        synchronized (this) {
            mPrivateIdentityLookups.clear();
            mPrivateObservedAccounts.clear();
            mPrivatePendingNickMoves.clear();
            mPrivateTransportEpoch++;
            // A failed socket can report both the connect error callback and the disconnect
            // listener. Process that failure once, otherwise two callbacks would skip an
            // endpoint or unexpectedly queue another reconnect after a user disconnect.
            if (!mConnected && !mConnecting && !mDisconnecting)
                return;
            ConnectionDiagnostics.Failure failure = ConnectionDiagnostics.classify(reason);
            if (!mDisconnecting && (!mUserDisconnectRequest ||
                    failure == ConnectionDiagnostics.Failure.CERTIFICATE_REJECTED)) {
                android.content.Context context = mManager.getContext();
                String detail = context.getString(failure.messageRes);
                if (failure == ConnectionDiagnostics.Failure.UNKNOWN && reason != null)
                    detail += " (" + reason.getClass().getSimpleName() + ")";
                recordConnectionEvent(connection, "failure." + failure.name(),
                        context.getString(mConnected ? R.string.connection_event_lost :
                                R.string.connection_event_failed, connectionEndpoint(), detail), reason);
            }
            if (mAutoRunHelper != null)
                mAutoRunHelper.cancelUserCommandExecution();
        }
        if (isDisconnecting()) {
            notifyFullyDisconnected();
            return;
        }
        synchronized (this) {
            setConnected(false);
            mConnecting = false;
            if (mDisconnecting) {
                notifyFullyDisconnected();
                return;
            }
            if (mUserDisconnectRequest)
                return;
        }
        List<String> fallbackAddresses = mServerConfig.getConnectionAddresses();
        if (fallbackAddresses.size() > 1) {
            mActiveAddressIndex = (mActiveAddressIndex + 1) % fallbackAddresses.size();
            if (mEndpointFailoverAttempts < fallbackAddresses.size() - 1) {
                mEndpointFailoverAttempts++;
                Log.i("ServerConnectionInfo", "Endpoint failed; trying fallback " +
                        (mActiveAddressIndex + 1) + "/" + fallbackAddresses.size() +
                        " immediately");
                recordConnectionEvent(connection, "fallback",
                        mManager.getContext().getString(R.string.connection_event_fallback), null);
                mReconnectQueueTime = System.nanoTime();
                // Endpoint failover is part of this connection attempt and must not be gated by
                // the user's later automatic-reconnection preference.
                mReconnectHandler.post(this::connect);
                return;
            }
        }
        // Every configured endpoint has failed once. Only now apply the normal reconnect policy
        // before starting a new round from the next (normally primary) endpoint.
        mEndpointFailoverAttempts = 0;
        int reconnectDelay = mManager.getReconnectDelay(mCurrentReconnectAttempt++);
        if (reconnectDelay == -1)
            return;
        Log.i("ServerConnectionInfo", "Queuing reconnect in " + reconnectDelay + " ms");
        if (!AppSettings.isReconnectWiFiOnly() ||
                ServerConnectionManager.isWifiConnected(mManager.getContext()))
            recordConnectionEvent(connection, "retry.delayMs=" + reconnectDelay,
                    mManager.getContext().getString(R.string.connection_event_retry,
                            (int) ((reconnectDelay + 999L) / 1000L)), null);
        mReconnectQueueTime = System.nanoTime();
        mReconnectHandler.postDelayed(mReconnectRunnable, reconnectDelay);
    }

    private void notifyFullyDisconnected() {
        synchronized (this) {
            setConnected(false);
            mConnecting = false;
            mDisconnecting = false;
        }
        mManager.notifyConnectionFullyDisconnected(this);
    }

    public synchronized void close() {
        Log.i("ServerConnectionInfo", "Closing");
        if (getApiInstance() != null) {
            MessageStorageApi m = getApiInstance().getMessageStorageApi();
            if (m != null && m instanceof SQLiteMessageStorageApi)
                ((SQLiteMessageStorageApi) m).close();
            ServerConnectionData connectionData = ((ServerConnectionApi) getApiInstance())
                    .getServerConnectionData();
            connectionData.setMessageStorageApi(new StubMessageStorageApi());
            connectionData.setChannelDataStorage(null);
        }
        if (mSQLiteMiscStorage != null)
            mSQLiteMiscStorage.close();
    }

    public void notifyConnectivityChanged(boolean hasAnyConnectivity, boolean hasWifi) {
        mReconnectHandler.removeCallbacks(mReconnectRunnable);

        if (!hasAnyConnectivity || !AppSettings.isReconnectEnabled() ||
                (AppSettings.isReconnectWiFiOnly() && !hasWifi))
            return;
        if (AppSettings.isReconnectOnConnectivityChangeEnabled()) {
            connect(); // this will be ignored if we are already connected
        } else if (mReconnectQueueTime != -1L) {
            long reconnectDelay = mManager.getReconnectDelay(mCurrentReconnectAttempt++);
            if (reconnectDelay == -1)
                return;
            reconnectDelay = reconnectDelay - (System.nanoTime() - mReconnectQueueTime) / 1000000L;
            if (reconnectDelay <= 0L)
                connect();
            else
                mReconnectHandler.postDelayed(mReconnectRunnable, reconnectDelay);
        }
    }

    public UUID getUUID() {
        return mServerConfig.uuid;
    }

    public MonitoredUsersManager getMonitoredUsersManager() { return mMonitoredUsers; }

    public String getName() {
        return mServerConfig.name;
    }

    public boolean shouldHideJoinPartMessages() {
        return mServerConfig.shouldHideJoinPartMessages();
    }

    /** Same endpoint scope used by the passive identity collector. */
    public String getIdentityArchiveNetwork() {
        return mConnectionRequest==null?"":io.mrarm.irc.identity.IdentityRecognition.network(
                mConnectionRequest.getServerIP(),mConnectionRequest.getServerPort());
    }

    public String getServerAddress() {
        List<String> addresses = mServerConfig.getConnectionAddresses();
        return addresses.isEmpty() ? mServerConfig.address :
                addresses.get(Math.min(mActiveAddressIndex, addresses.size() - 1));
    }

    /** Resolve an open PVT from the IRC session, even if drawer updates are delayed. */
    public String findOpenPrivateConversation(String nick,
            io.mrarm.chatlib.irc.ServerConnectionData data) {
        if (nick == null || data == null || nick.isEmpty())
            return null;
        // Channel-list callbacks update mChannels asynchronously; an incoming QUIT can
        // race with them. The live IRC state is authoritative for a connected session.
        String live = PrivatePresenceTarget.find(nick, data.getJoinedChannelList(),
                data.getSupportList());
        if (live != null)
            return live;
        synchronized (this) {
            return PrivatePresenceTarget.find(nick, mChannels, data.getSupportList());
        }
    }

    /** Writes the actual remote QUIT into an already-open PVT, preserving its reason. */
    public void onPrivateQuit(io.mrarm.chatlib.irc.ServerConnectionData data,
                              io.mrarm.chatlib.irc.MessagePrefix sender, String reason) {
        if (sender == null || sender.getNick() == null || data == null)
            return;
        String nick = sender.getNick();
        synchronized(this) {mPrivateObservedAccounts.remove(nick.toLowerCase(Locale.ROOT));}
        mMonitoredUsers.notePrivateQuit(data, nick);
        cancelPendingPrivateOffline(nick);
        boolean enabled = ChatSettings.shouldShowPrivatePresenceEvents();
        if (!enabled || data.getSupportList().getCaseMapping().equals(nick, data.getUserNick()))
            return;
        String target = findOpenPrivateConversation(nick, data);
        final String logNick = DiagnosticLog.pseudonym("nick", nick);
        DiagnosticLog.d("PVT_PRESENCE", () -> "QUIT received nick=" + logNick
                + " pvtFound=" + (target != null) + " liveQueries="
                + countPrivateQueries(data.getJoinedChannelList(), data.getSupportList()));
        if (target == null) return;
        io.mrarm.chatlib.dto.MessageSenderInfo info =
                new io.mrarm.chatlib.dto.MessageSenderInfo(nick, sender.getUser(), sender.getHost(),
                        null, null);
        storePrivatePresence(target, new io.mrarm.chatlib.dto.MessageInfo.Builder(
                info, reason, io.mrarm.chatlib.dto.MessageInfo.MessageType.QUIT).build());
    }

    private static int countPrivateQueries(List<String> names,
            io.mrarm.chatlib.irc.ServerSupportList support) {
        if (names == null || support == null) return 0;
        int count = 0;
        for (String name : names)
            if (name != null && !name.isEmpty()
                    && !support.getSupportedChannelTypes().contains(name.charAt(0)))
                count++;
        return count;
    }

    private void storePrivatePresence(String target, io.mrarm.chatlib.dto.MessageInfo message) {
        ChatApi api = getApiInstance();
        final String targetId = DiagnosticLog.pseudonym("pvt", target);
        if (!(api instanceof ServerConnectionApi) || target == null) {
            DiagnosticLog.w("PVT_PRESENCE",
                    () -> "Cannot save event: no active IRC storage pvt=" + targetId, null);
            return;
        }
        ((ServerConnectionApi) api).getServerConnectionData().getMessageStorageApi()
                .addMessage(target, message,
                        ignored -> DiagnosticLog.d("PVT_PRESENCE",
                                () -> "Event saved pvt=" + targetId + " type="
                                        + message.getType()),
                        e -> {
                            DiagnosticLog.w("PVT_PRESENCE",
                                    () -> "Event storage failed pvt=" + targetId, e);
                            Log.w("ServerConnectionInfo", "Could not store PVT presence event", e);
                        });
    }

    private void cancelPendingPrivateOffline(String nick) {
        if (nick == null) return;
        mPrivatePresenceHandler.post(() -> {
            for (String key : new ArrayList<>(mPendingPrivateOffline.keySet())) {
                if (key.equalsIgnoreCase(nick)) {
                    Runnable pending = mPendingPrivateOffline.remove(key);
                    mPrivatePresenceHandler.removeCallbacks(pending);
                }
            }
        });
    }

    private void onPassivePrivateOffline(String nick) {
        if (nick == null || !ChatSettings.shouldShowPrivatePresenceEvents() || !isConnected())
            return;
        mPrivatePresenceHandler.post(() -> {
            if (!isConnected() || !ChatSettings.shouldShowPrivatePresenceEvents()) return;
            String key = nick.toLowerCase(Locale.ROOT);
            if (mPendingPrivateOffline.containsKey(key)) return;
            Runnable task = () -> {
                mPendingPrivateOffline.remove(key);
                if (!isConnected() || !ChatSettings.shouldShowPrivatePresenceEvents()) return;
                ChatApi api = getApiInstance();
                if (!(api instanceof ServerConnectionApi)) return;
                ServerConnectionData data =
                        ((ServerConnectionApi) api).getServerConnectionData();
                String target = findOpenPrivateConversation(nick, data);
                if (target != null)
                    storePrivatePresence(target, new io.mrarm.chatlib.dto.MessageInfo.Builder(
                            new io.mrarm.chatlib.dto.MessageSenderInfo(nick, null, null,
                                    null, null),
                            null,
                            io.mrarm.chatlib.dto.MessageInfo.MessageType.PRIVATE_PRESENCE_OFFLINE)
                            .build());
            };
            mPendingPrivateOffline.put(key, task);
            mPrivatePresenceHandler.postDelayed(task, 1500L);
        });
    }

    /** True when a private-query tab with this nickname already exists. */
    public boolean hasOpenConversation(String nick) {
        if (nick == null)
            return false;
        List<String> channels = getChannels();
        if (channels == null)
            return false;
        for (String channel : channels) {
            if (nick.equalsIgnoreCase(channel))
                return true;
        }
        return false;
    }

    public synchronized ChatApi getApiInstance() {
        return mApi;
    }

    public synchronized SQLiteMiscStorage getSQLiteMiscStorage() {
        return mSQLiteMiscStorage;
    }

    public MessageId.Parser getMessageIdParser() {
        // NOTE: We hardcode it to to SQLite here, as this is the only storage type we current use.
        // This might need to be changed if we switch storage type in the future.
        return SQLiteMessageStorageApi.getMessageIdParserInstance();
    }

    public boolean isConnected() {
        synchronized (this) {
            return mConnected;
        }
    }

    public void setConnected(boolean connected) {
        synchronized (this) {
            mConnected = connected;
        }
        notifyInfoChanged();
    }

    public boolean isConnecting() {
        synchronized (this) {
            return mConnecting;
        }
    }

    public boolean isDisconnecting() {
        synchronized (this) {
            return mDisconnecting;
        }
    }

    public boolean hasUserDisconnectRequest() {
        synchronized (this) {
            return mUserDisconnectRequest;
        }
    }

    public List<String> getChannels() {
        synchronized (this) {
            return mChannels;
        }
    }

    public synchronized void rememberServiceNick(String nick) {
        if (nick != null && !nick.trim().isEmpty())
            mServiceNicks.add(nick);
    }

    public synchronized boolean isKnownServiceNick(String nick) {
        if (nick == null)
            return false;
        for (String item : mServiceNicks) {
            if (item.equalsIgnoreCase(nick))
                return true;
        }
        return false;
    }

    public synchronized List<String> getServiceNicks() {
        return new ArrayList<>(mServiceNicks);
    }

    private synchronized void renameServiceNick(String oldNick, String newNick) {
        String found = null;
        for (String item : mServiceNicks) {
            if (item.equalsIgnoreCase(oldNick)) {
                found = item;
                break;
            }
        }
        if (found != null) {
            mServiceNicks.remove(found);
            rememberServiceNick(newNick);
        }
    }

    private WhoXAccountHandler getWhoXAccountHandler() {
        ChatApi api = getApiInstance();
        if (!(api instanceof IRCConnection))
            return null;
        return ((IRCConnection) api).getServerConnectionData().getCommandHandlerList()
                .getHandler(WhoXAccountHandler.class);
    }

    private boolean isPrivateConversationName(String name) {
        ChatApi api = getApiInstance();
        if (name == null || name.isEmpty() || !(api instanceof ServerConnectionApi))
            return false;
        ServerConnectionData data = ((ServerConnectionApi) api).getServerConnectionData();
        if (data.getSupportList().getStatusMessageChannel(name) != null)
            return false;
        return !data.getSupportList().getSupportedChannelTypes().contains(name.charAt(0));
    }

    private void rememberPrivateConversationNickChange(String oldNick, String newNick) {
        synchronized(this) {
            if(oldNick!=null)mPrivateObservedAccounts.remove(oldNick.toLowerCase(Locale.ROOT));
            if(newNick!=null)mPrivateObservedAccounts.remove(newNick.toLowerCase(Locale.ROOT));
        }
        WhoXAccountHandler handler = getWhoXAccountHandler();
        if (handler != null)
            handler.renameNick(oldNick, newNick);
    }

    /**
     * Captures a stable IRC account for private queries while their current nickname is known.
     * This is intentionally best-effort and never blocks opening the conversation.
     */
    private void capturePrivateConversationIdentities(List<String> channels) {
        if (!isConnected() || channels == null)
            return;
        for (String channel : channels)
            capturePrivateConversationIdentity(channel);
    }

    private void capturePrivateConversationIdentity(String nick) {
        if (!isConnected() || !isPrivateConversationName(nick))
            return;
        // In archive mode, opening a tab or reconnecting an old nickname is
        // not evidence that the present user owns its historical conversation.
        if(IdentityArchiveSettings.isEnabled(mManager.getContext()))return;
        WhoXAccountHandler handler = getWhoXAccountHandler();
        if (handler == null || handler.getAccount(nick) != null)
            return;

        String key = nick.toLowerCase(Locale.ROOT);
        synchronized (this) {
            if (!mPrivateIdentityLookups.add(key))
                return;
        }
        ChatApi api = getApiInstance();
        if (api == null)
            return;
        api.sendWhois(nick, info -> {
            if (info != null)
                handler.remember(info.getNick(), info.getLoggedInAsAccount());
        }, error -> {
            // A user without an account, or a nick that disappeared meanwhile, is simply left
            // unresolved. The lookup may be retried on a later transport connection.
        });
    }

    /**
     * Reconciles PVT tabs after reconnect without guessing from nickname spelling. Historical
     * nick -> account identity is matched against fresh WHOX data from the channels we rejoin.
     */
    private void reconcilePrivateConversationsAfterReconnect(IRCConnection connection,
                                                              List<String> previousChannels,
                                                              List<String> joinedChannels) {
        WhoXAccountHandler handler = getWhoXAccountHandler();
        if (handler == null || previousChannels == null || joinedChannels == null)
            return;

        if(IdentityArchiveSettings.isEnabled(mManager.getContext())) {
            reconcileArchivedPrivateQueries(connection,handler,previousChannels,joinedChannels);
            return;
        }

        Map<String, String> knownAccounts = handler.snapshotKnownAccounts();
        List<String> privateQueries = new ArrayList<>();
        for (String item : previousChannels) {
            if (isPrivateConversationName(item) && getAccountIgnoreCase(knownAccounts, item) != null)
                privateQueries.add(item);
        }
        if (privateQueries.isEmpty())
            return;

        List<String> scanChannels = new ArrayList<>();
        for (String item : joinedChannels) {
            if (item == null || item.isEmpty() || isPrivateConversationName(item))
                continue;
            boolean duplicate = false;
            for (String existing : scanChannels) {
                if (existing.equalsIgnoreCase(item)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate)
                scanChannels.add(item);
        }
        if (scanChannels.isEmpty())
            return;

        AtomicInteger pending = new AtomicInteger(scanChannels.size());
        Runnable scanFinished = () -> {
            if (pending.decrementAndGet() == 0)
                applyPrivateConversationReconnectMatches(
                        handler, privateQueries, knownAccounts);
        };
        for (String channel : scanChannels) {
            String token = handler.begin(channel, scanFinished);
            connection.sendCommandRaw("WHO " + channel + " %tna," + token, null,
                    error -> scanFinished.run());
        }
    }

    private void applyPrivateConversationReconnectMatches(WhoXAccountHandler handler,
                                                           List<String> privateQueries,
                                                           Map<String, String> knownAccounts) {
        Map<String, String> renames = PrivateConversationReconnectReconciler.findRenames(
                privateQueries, knownAccounts, handler.snapshotCurrentAccounts());
        for (Map.Entry<String, String> rename : renames.entrySet()) {
            String oldNick = rename.getKey();
            String newNick = rename.getValue();
            if (!hasOpenConversation(oldNick))
                continue;

            // WHOX/account matching identifies the likely current nick. Confirm that the old nick
            // itself is no longer online before changing the visible query.
            ChatApi api = getApiInstance();
            if (api == null)
                continue;
            api.sendWhois(oldNick, info -> {
                if (info != null)
                    handler.remember(info.getNick(), info.getLoggedInAsAccount());
            }, error -> {
                if (error instanceof NumericReplyException
                        &&((NumericReplyException)error).getErrorCommandId()==WhoisCommandHandler.ERR_NOSUCHNICK
                        &&isConnected() && hasOpenConversation(oldNick)
                        &&!IdentityArchiveSettings.isEnabled(mManager.getContext()))
                    renamePrivateConversation(oldNick, newNick);
            });
        }
    }

    /**
     * A direct, live private message is evidence for its sender, unlike opening
     * an old tab or searching a nickname in the archive. No message content is
     * sent to the identity worker. Replays and service traffic are rejected by
     * the caller. Missing account tags trigger at most one WHOIS per observed
     * mask per transport; the reply must confirm that exact mask.
     */
    public void observePrivateMessageIdentity(ServerConnectionData data,String nick,String ident,
                                               String host,String account) {
        android.content.Context ctx=mManager.getContext();
        if(!IdentityArchiveSettings.isEnabled(ctx)||!isConnected()||nick==null||ident==null||host==null
                ||nick.isEmpty()||ident.isEmpty()||host.isEmpty())return;
        ChatApi api=getApiInstance();
        if(!(api instanceof ServerConnectionApi)
                ||((ServerConnectionApi)api).getServerConnectionData()!=data)return;
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        if(mapping.equals(nick,data.getUserNick())||isKnownServiceNick(nick))return;
        String network=getIdentityArchiveNetwork();
        if(network.isEmpty())return;
        long epoch=mPrivateTransportEpoch,g=IdentityArchive.generation(),at=System.currentTimeMillis();
        String key=nick.toLowerCase(Locale.ROOT);
        final PrivateLiveEvidence observation;
        boolean record=false,lookup=false;
        synchronized(this) {
            PrivateLiveEvidence previous=mPrivateObservedAccounts.get(key);
            if(previous==null||previous.generation!=g||!previous.ident.equals(ident)
                    ||!previous.host.equalsIgnoreCase(host)) {
                if(previous==null&&mPrivateObservedAccounts.size()>=512)return;
                previous=new PrivateLiveEvidence(ident,host,g);
                mPrivateObservedAccounts.put(key,previous);
            }
            observation=previous;
            if(account!=null) {
                if(PrivateAccountReconnectPolicy.authenticated(account)) {
                    record=!mapping.equals(account,observation.account)||at-observation.lastRecordAt>=300_000L;
                    observation.account=account;
                    if(record)observation.lastRecordAt=at;
                } else {
                    observation.account="*";
                }
                // A server account tag (including logout) supersedes a pending WHOIS.
                observation.whoisStarted=true;
            } else if(!observation.whoisStarted&&observation.account==null) {
                observation.whoisStarted=true;
                lookup=true;
            }
        }
        if(!record&&!lookup)return;
        final boolean shouldRecord=record,shouldLookup=lookup;
        java.util.function.Consumer<Boolean> proceed=unused->{
            if(shouldRecord) {
                queuePrivateBinding(network,mapping,nick,ident,host,account,at,g,unused);
            } else if(shouldLookup&&archiveSessionCurrent(api,network,mapping,epoch,g)) {
                api.sendWhois(nick,info -> {
                    if(info==null||!archiveSessionCurrent(api,network,mapping,epoch,g)
                            ||!mapping.equals(nick,info.getNick())||!ident.equals(info.getUser())
                            ||!host.equalsIgnoreCase(info.getHost())
                            ||!PrivateAccountReconnectPolicy.authenticated(info.getLoggedInAsAccount()))return;
                    synchronized(this) {
                        if(mPrivateObservedAccounts.get(key)!=observation||observation.account!=null)return;
                        observation.account=info.getLoggedInAsAccount();
                        observation.lastRecordAt=at;
                    }
                    queuePrivateBinding(network,mapping,nick,ident,host,info.getLoggedInAsAccount(),at,g,unused);
                },error -> {});
            }
        };
        Boolean unused;
        synchronized(this) {unused=observation.unusedHistory;}
        if(unused!=null)proceed.accept(unused);
        else if(api.getMessageStorageApi() instanceof SQLiteMessageStorageApi) {
            ((SQLiteMessageStorageApi)api.getMessageStorageApi()).isPrivateHistoryUnused(nick,empty->{
                synchronized(this) {
                    if(observation.unusedHistory==null)observation.unusedHistory=empty;
                }
                proceed.accept(empty);
            },error->proceed.accept(false));
        } else proceed.accept(false);
    }

    private void queuePrivateBinding(String network,IRCCaseMapping mapping,String nick,String ident,
                                     String host,String account,long at,long generation,boolean allowCreate) {
        String server=getUUID().toString();
        android.content.Context ctx=mManager.getContext();
        IdentityRecognition.Sample sample=new IdentityRecognition.Sample(network,mapping,nick,ident,host,account,at);
        PRIVATE_IDENTITY_WORKER.execute(()->{
            try {IdentityArchive.get(ctx).rememberPrivateAccount(server,sample,generation,allowCreate);}
            catch(RuntimeException e) {Log.w("ServerConnectionInfo","Unable to record private identity");}
        });
    }

    /** Explicitly link a pre-existing, unbound PVT to a verified current account.
     * The user must acknowledge that older nick-based history is not proof of
     * identity. Never override an already conflicted binding. */
    public void confirmPrivateHistoryAccount(android.content.Context ui,String nick) {
        ChatApi api=getApiInstance();
        if(!(api instanceof ServerConnectionApi)||!hasOpenConversation(nick)
                ||!IdentityArchiveSettings.isEnabled(mManager.getContext()))return;
        IRCCaseMapping mapping=((ServerConnectionApi)api).getServerConnectionData().getSupportList().getCaseMapping();
        String network=getIdentityArchiveNetwork();
        long epoch=mPrivateTransportEpoch,g=IdentityArchive.generation();
        Runnable failure=()->mPrivatePresenceHandler.post(()->privateBindingToast(ui,false));
        api.sendWhois(nick,info->{
            if(info==null||!archiveSessionCurrent(api,network,mapping,epoch,g)
                    ||!mapping.equals(nick,info.getNick())||info.getUser()==null||info.getHost()==null
                    ||!PrivateAccountReconnectPolicy.authenticated(info.getLoggedInAsAccount())) {failure.run();return;}
            String account=info.getLoggedInAsAccount(),ident=info.getUser(),host=info.getHost();
            mPrivatePresenceHandler.post(()->{
                if(!privateBindingUiAlive(ui)||!archiveSessionCurrent(api,network,mapping,epoch,g)
                        ||!hasOpenConversation(nick))return;
                new androidx.appcompat.app.AlertDialog.Builder(ui)
                        .setTitle(R.string.private_identity_bind_title)
                        .setMessage(ui.getString(R.string.private_identity_bind_confirm,nick,account))
                        .setNegativeButton(android.R.string.cancel,null)
                        .setPositiveButton(android.R.string.ok,(d,w)->{
                            if(!archiveSessionCurrent(api,network,mapping,epoch,g)) {failure.run();return;}
                            api.sendWhois(nick,confirmed->{
                                if(confirmed==null||!archiveSessionCurrent(api,network,mapping,epoch,g)
                                        ||!hasOpenConversation(nick)||!mapping.equals(nick,confirmed.getNick())
                                        ||!ident.equals(confirmed.getUser())||!host.equalsIgnoreCase(confirmed.getHost())
                                        ||!mapping.equals(account,confirmed.getLoggedInAsAccount())) {failure.run();return;}
                                PRIVATE_IDENTITY_WORKER.execute(()->{
                                    boolean ok=false;
                                    try {
                                        if(archiveSessionCurrent(api,network,mapping,epoch,g))
                                            ok=IdentityArchive.get(mManager.getContext()).rememberPrivateAccount(
                                                    getUUID().toString(),new IdentityRecognition.Sample(network,mapping,
                                                            nick,ident,host,account,System.currentTimeMillis()),g,true);
                                    } catch(RuntimeException e) {Log.w("ServerConnectionInfo","Unable to link private history");}
                                    final boolean success=ok;
                                    mPrivatePresenceHandler.post(()->privateBindingToast(ui,success));
                                });
                            },error->failure.run());
                        }).show();
            });
        },error->failure.run());
    }

    private static boolean privateBindingUiAlive(android.content.Context ui) {
        return !(ui instanceof android.app.Activity)
                ||(!((android.app.Activity)ui).isFinishing()&&!((android.app.Activity)ui).isDestroyed());
    }

    private static void privateBindingToast(android.content.Context ui,boolean success) {
        if(privateBindingUiAlive(ui))android.widget.Toast.makeText(ui,success?
                R.string.private_identity_bind_done:R.string.private_identity_bind_failed,android.widget.Toast.LENGTH_LONG).show();
    }

    /** A real incoming PVT from a reused old nickname is a new query, not an
     * alias of the previous occupant's renamed tab. */
    public boolean clearPrivateAliasForIncoming(String nick) {
        if(!IdentityArchiveSettings.isEnabled(mManager.getContext())||nick==null)return false;
        synchronized(this) {
            String key=nick.toLowerCase(Locale.ROOT);
            if(mQueryNickAliases.remove(key)==null)return false;
            mPrivateObservedAccounts.remove(key);
            return true;
        }
    }

    private boolean archiveSessionCurrent(ChatApi api,String network,IRCCaseMapping mapping,long epoch,long generation) {
        return mPrivateTransportEpoch==epoch&&IdentityArchive.generation()==generation&&isConnected()
                &&getApiInstance()==api&&IdentityArchiveSettings.isEnabled(mManager.getContext())
                &&network.equals(getIdentityArchiveNetwork())&&api instanceof ServerConnectionApi
                &&((ServerConnectionApi)api).getServerConnectionData().getSupportList().getCaseMapping()==mapping;
    }

    private void reconcileArchivedPrivateQueries(IRCConnection connection,WhoXAccountHandler handler,
                                                  List<String> previous,List<String> joined) {
        String network=getIdentityArchiveNetwork(),server=getUUID().toString();
        if(network.isEmpty())return;
        IRCCaseMapping mapping=connection.getServerConnectionData().getSupportList().getCaseMapping();
        long epoch=mPrivateTransportEpoch,g=IdentityArchive.generation();
        List<String> queries=new ArrayList<>(),scan=new ArrayList<>();
        for(String name:previous)if(isPrivateConversationName(name))queries.add(name);
        for(String name:joined)if(name!=null&&!name.isEmpty()&&!isPrivateConversationName(name)
                &&!scan.contains(name))scan.add(name);
        if(queries.isEmpty()||scan.isEmpty())return;
        android.content.Context ctx=mManager.getContext();
        PRIVATE_IDENTITY_WORKER.execute(()->{
            try {
                if(!archiveSessionCurrent(connection,network,mapping,epoch,g))return;
                IdentityArchive archive=IdentityArchive.get(ctx);
                Map<String,String> bound=new LinkedHashMap<>();
                Map<String,IdentityArchive.PrivateBinding> bindings=new LinkedHashMap<>();
                for(String nick:queries) {
                    IdentityArchive.PrivateBinding b=archive.findPrivateBinding(server,network,mapping,nick);
                    if(b!=null&&!b.conflicted) {bound.put(nick,b.account);bindings.put(nick,b);}
                }
                if(bound.isEmpty())return;
                // Track only accounts of interest and old nicknames for this scan.
                // The general WHOX cache is bounded and may contain unrelated
                // historical/current lookups; it is not proof of unique presence.
                Map<String,String> observed=new LinkedHashMap<>();
                AtomicInteger pending=new AtomicInteger(scan.size());
                java.util.concurrent.atomic.AtomicBoolean failed=new java.util.concurrent.atomic.AtomicBoolean();
                for(String channel:scan) {
                    if(!archiveSessionCurrent(connection,network,mapping,epoch,g))return;
                    java.util.concurrent.atomic.AtomicBoolean finished=new java.util.concurrent.atomic.AtomicBoolean();
                    Runnable done=()->{
                        if(!finished.compareAndSet(false,true))return;
                        if(pending.decrementAndGet()==0&&!failed.get()
                                &&archiveSessionCurrent(connection,network,mapping,epoch,g)) {
                            Map<String,String> snapshot;
                            synchronized(observed) {snapshot=new LinkedHashMap<>(observed);}
                            Map<String,String> renames=PrivateAccountReconnectPolicy.findRenames(
                                    queries,bound,snapshot,mapping);
                            for(Map.Entry<String,String> rename:renames.entrySet())
                                verifyArchivedPrivateRename(connection,network,mapping,epoch,g,
                                        rename.getKey(),rename.getValue(),bindings.get(rename.getKey()));
                        }
                    };
                    String token=handler.begin(channel,done,(nick,account)->{
                        boolean relevant=false;
                        for(String query:queries)if(mapping.equals(query,nick)) {relevant=true;break;}
                        if(!relevant&&PrivateAccountReconnectPolicy.authenticated(account))
                            for(String expected:bound.values())if(mapping.equals(expected,account)) {relevant=true;break;}
                        synchronized(observed) {
                            String existing=null;
                            for(String n:observed.keySet())if(mapping.equals(n,nick)) {existing=n;break;}
                            if(existing!=null) {
                                if(!mapping.equals(observed.get(existing),account))failed.set(true);
                            } else if(relevant) {
                                if(observed.size()>=512)failed.set(true);
                                else observed.put(nick,account);
                            }
                        }
                    });
                    connection.sendCommandRaw("WHO "+channel+" %tna,"+token,null,error->{failed.set(true);done.run();});
                }
            } catch(RuntimeException e) {Log.w("ServerConnectionInfo","Private identity reconciliation unavailable");}
        });
    }

    private void verifyArchivedPrivateRename(IRCConnection connection,String network,IRCCaseMapping mapping,
            long epoch,long generation,String oldNick,String newNick,IdentityArchive.PrivateBinding binding) {
        if(binding==null||!archiveSessionCurrent(connection,network,mapping,epoch,generation)
                ||!hasOpenConversation(oldNick)||hasOpenConversation(newNick))return;
        // A timeout, disconnected transport or other WHOIS failure is not proof
        // that the old nickname is free. Only server numeric 401 qualifies.
        connection.sendWhois(oldNick,info->{},error->{
            if(!(error instanceof NumericReplyException)
                    ||((NumericReplyException)error).getErrorCommandId()!=WhoisCommandHandler.ERR_NOSUCHNICK
                    ||!archiveSessionCurrent(connection,network,mapping,epoch,generation))return;
            connection.sendWhois(newNick,info->{
                if(info==null||!archiveSessionCurrent(connection,network,mapping,epoch,generation)
                        ||!mapping.equals(newNick,info.getNick())
                        ||!mapping.equals(binding.account,info.getLoggedInAsAccount()))return;
                // Recheck the transport, current mask and binding on the
                // serial worker before moving any history.
                String ident=info.getUser(),host=info.getHost();
                if(ident==null||host==null)return;
                PRIVATE_IDENTITY_WORKER.execute(()->{
                    java.util.function.BooleanSupplier peerStillVerified=()->{
                        io.mrarm.chatlib.irc.IrcIdentityCache.Identity live=
                                connection.getServerConnectionData().getIdentityCache().get(newNick);
                        synchronized(this) {
                            if(mPrivateObservedAccounts.containsKey(oldNick.toLowerCase(Locale.ROOT)))return false;
                        }
                        return live!=null&&ident.equals(live.ident)&&host.equalsIgnoreCase(live.host)
                                &&live.accountKnown&&mapping.equals(binding.account,live.account);
                    };
                    if(peerStillVerified.getAsBoolean())
                        safePrivateHistoryMove(connection,network,mapping,epoch,generation,oldNick,newNick,binding,true,
                                peerStillVerified);
                });
            },failure->{});
        });
    }

    /** Explicit live NICK events retain their existing continuity, but never
     * merge with another stored history while the identity archive is enabled. */
    private void followVerifiedLiveNickChange(ServerConnectionData data,String oldNick,String newNick) {
        ChatApi api=getApiInstance();
        if(!(api instanceof ServerConnectionApi)||((ServerConnectionApi)api).getServerConnectionData()!=data
                ||oldNick==null||newNick==null||oldNick.equalsIgnoreCase(newNick))return;
        final PrivateLiveEvidence observation;
        synchronized(this) {
            if((!hasOpenConversation(oldNick)&&!mPrivatePendingNickMoves.contains(oldNick.toLowerCase(Locale.ROOT)))
                    ||hasOpenConversation(newNick))return;
            observation=mPrivateObservedAccounts.get(oldNick.toLowerCase(Locale.ROOT));
            mPrivatePendingNickMoves.add(newNick.toLowerCase(Locale.ROOT));
        }
        // Capture the sender's live identity before the IRC parser moves its
        // cache entry to the new nickname. A NICK alone does not establish
        // ownership of an old nick-based private history.
        io.mrarm.chatlib.irc.IrcIdentityCache.Identity live=data.getIdentityCache().get(oldNick);
        String network=getIdentityArchiveNetwork();
        IRCCaseMapping mapping=data.getSupportList().getCaseMapping();
        long epoch=mPrivateTransportEpoch,g=IdentityArchive.generation();
        PRIVATE_IDENTITY_WORKER.execute(()->{
            try {
                IdentityArchive.PrivateBinding binding=IdentityArchive.get(mManager.getContext())
                        .findPrivateBinding(getUUID().toString(),network,mapping,oldNick);
                if(live==null)return;
                if(binding!=null) {
                    if(!live.accountKnown||!mapping.equals(binding.account,live.account))return;
                } else {
                    synchronized(this) {
                        if(observation==null||observation.generation!=g
                                ||!Boolean.TRUE.equals(observation.unusedHistory)
                                ||!observation.ident.equals(live.ident)
                                ||!observation.host.equalsIgnoreCase(live.host))return;
                    }
                }
                safePrivateHistoryMove(api,network,mapping,epoch,g,oldNick,newNick,binding,false,()->true);
            } catch(RuntimeException e) {Log.w("ServerConnectionInfo","Private nickname continuity unavailable");}
            finally {synchronized(this) {mPrivatePendingNickMoves.remove(newNick.toLowerCase(Locale.ROOT));}}
        });
    }

    private void safePrivateHistoryMove(ChatApi api,String network,IRCCaseMapping mapping,long epoch,long generation,
            String oldNick,String newNick,IdentityArchive.PrivateBinding binding,boolean reconnect,
            java.util.function.BooleanSupplier peerStillVerified) {
        if(!archiveSessionCurrent(api,network,mapping,epoch,generation)
                ||oldNick==null||newNick==null||mapping.equals(oldNick,newNick)
                ||!hasOpenConversation(oldNick)||hasOpenConversation(newNick)
                ||(binding!=null&&binding.conflicted)||(reconnect&&binding==null)
                ||!peerStillVerified.getAsBoolean())return;
        MessageStorageApi storage=api.getMessageStorageApi();
        if(!(storage instanceof SQLiteMessageStorageApi))return;
        String server=getUUID().toString();
        IdentityArchive archive=IdentityArchive.get(mManager.getContext());
        java.util.function.BooleanSupplier valid=()->{
            if(!archiveSessionCurrent(api,network,mapping,epoch,generation)
                    ||!hasOpenConversation(oldNick)||hasOpenConversation(newNick)
                    ||!peerStillVerified.getAsBoolean())return false;
            if(binding!=null)return archive.canMovePrivateBinding(server,network,mapping,oldNick,newNick,
                    binding.accountId,generation);
            return archive.findPrivateBinding(server,network,mapping,oldNick)==null
                    &&archive.findPrivateBinding(server,network,mapping,newNick)==null;
        };
        try {
            // The serial private worker waits for the separate storage
            // executor, not the UI or IRC thread. Consecutive NICK changes
            // can therefore follow the result of the preceding move.
            ((SQLiteMessageStorageApi)storage).renameChannelIfUnused(oldNick,newNick,valid,ok->{
                try {
                    if(!ok)return;
                    if(binding!=null&&!archive.movePrivateBinding(server,network,mapping,oldNick,newNick,
                            binding.accountId,generation)) {
                        Log.w("ServerConnectionInfo","Private history moved; binding changed concurrently");
                    }
                    // Publish only after storage succeeds. No destination history
                    // was merged, and the original row IDs are unchanged.
                    if(getApiInstance()==api&&hasOpenConversation(oldNick)) {
                        synchronized(this) {PrivateConversationAliases.recordNickChange(mQueryNickAliases,oldNick,newNick);}
                        finishPrivateConversationRename(oldNick,newNick);
                    }
                } catch(RuntimeException e) {Log.w("ServerConnectionInfo","Private history metadata update failed");}
            },error->Log.w("ServerConnectionInfo","Non-merging private history move failed")).get();
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch(java.util.concurrent.ExecutionException|RuntimeException e) {
            Log.w("ServerConnectionInfo","Non-merging private history move unavailable");
        }
    }

    private static String getAccountIgnoreCase(Map<String, String> accounts, String nick) {
        if (accounts == null || nick == null)
            return null;
        for (Map.Entry<String, String> entry : accounts.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(nick))
                return entry.getValue();
        }
        return null;
    }

    /** Follows a user's NICK change instead of opening a second private-query tab. */
    private void renamePrivateConversation(String oldNick, String newNick) {
        if (oldNick == null || newNick == null || oldNick.equalsIgnoreCase(newNick))
            return;

        synchronized (this) {
            if (!PrivateConversationAliases.hasVisibleConversationForCurrentNick(
                    mChannels, mQueryNickAliases, oldNick))
                return;
            PrivateConversationAliases.recordNickChange(mQueryNickAliases, oldNick, newNick);
        }

        MessageStorageApi storage = getApiInstance().getMessageStorageApi();
        if (storage instanceof SQLiteMessageStorageApi) {
            /*
             * Keep the visible query on the old nickname until its persistent history has moved.
             * ChatPagerAdapter creates a new ChatMessagesFragment when the visible nickname
             * changes. Publishing that change first lets the new fragment load an empty history
             * and it will not automatically reload when the asynchronous DB migration finishes.
             *
             * SQLiteMessageStorageApi is single-threaded, so rapid A -> B -> C nickname changes
             * are migrated and finalized in the same order.
             */
            ((SQLiteMessageStorageApi) storage).renameChannel(oldNick, newNick,
                    ignored -> finishPrivateConversationRename(oldNick, newNick),
                    error -> {
                        Log.w("ServerConnectionInfo", "Unable to rename query history", error);
                        // Do not switch to an empty query if its persistent history
                        // did not move. Keep the old tab visible for a later retry.
                        synchronized (ServerConnectionInfo.this) {
                            String oldKey = oldNick.toLowerCase(Locale.ROOT);
                            if (newNick.equalsIgnoreCase(mQueryNickAliases.get(oldKey)))
                                mQueryNickAliases.remove(oldKey);
                        }
                    });
        } else {
            finishPrivateConversationRename(oldNick, newNick);
        }
    }

    private void finishPrivateConversationRename(String oldNick, String newNick) {
        List<String> renamed;
        synchronized (this) {
            renamed = mChannels == null ? new ArrayList<>() : new ArrayList<>(mChannels);
        }
        boolean destinationExists = false;
        for (String channel : renamed) {
            if (channel.equalsIgnoreCase(newNick)) {
                destinationExists = true;
                break;
            }
        }
        for (int i = renamed.size() - 1; i >= 0; i--) {
            if (!renamed.get(i).equalsIgnoreCase(oldNick))
                continue;
            if (destinationExists)
                renamed.remove(i);
            else {
                renamed.set(i, newNick);
                destinationExists = true;
            }
        }
        mChatUIData.renameChannel(oldNick, newNick);
        mNotificationData.discardRenamedChannel(oldNick);
        // The SQLite rename/merge is complete. Queued alerts must now open the new
        // PVT rather than an obsolete nickname, without using remapped row IDs.
        NotificationManager.getInstance().onPrivateConversationRenamed(this, oldNick, newNick);
        setChannels(renamed);
    }

    /** Deliberately conservative: an IRCop alone is not treated as a service. */
    public boolean isTrustedService(String nick, String user, String host) {
        if (isKnownServiceNick(nick))
            return true;
        if (nick == null)
            return false;
        String n = nick.toLowerCase(Locale.ROOT);
        boolean serviceName = n.endsWith("serv") || n.equals("nickserv") ||
                n.equals("chanserv") || n.equals("memoserv") || n.equals("operserv") ||
                n.equals("hostserv") || n.equals("botserv") || n.equals("helpserv") ||
                n.equals("global");
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        String u = user == null ? "" : user.toLowerCase(Locale.ROOT);
        boolean serviceIdentity = h.contains("service") || h.contains("services") ||
                u.equals("services") || u.equals("service");
        return serviceName || serviceIdentity;
    }

    public boolean hasChannel(String channel) {
        synchronized (this) {
            for (String c : mChannels) {
                if (c.equalsIgnoreCase(channel))
                    return true;
            }
            return false;
        }
    }

    /**
     * Registers a private conversation in chatlib before its UI is opened. This is the same
     * channel-list path used by the normal "message user" action and is intentionally queued on
     * the connection executor by {@link ChatApi#joinChannels}.
     */
    public void registerPrivateConversation(String nickname, Runnable onRegistered) {
        if (nickname == null || mApi == null)
            return;
        String target = nickname.trim();
        if (target.isEmpty())
            return;
        if (mApi instanceof ServerConnectionApi && ((ServerConnectionApi) mApi)
                .getServerConnectionData().getSupportList().getSupportedChannelTypes()
                .contains(target.charAt(0)))
            return;
        mApi.joinChannels(Collections.singletonList(target), ignored -> {
            capturePrivateConversationIdentity(target);
            if (onRegistered != null)
                onRegistered.run();
        }, null);
    }

    /** Adds a locally stored query to the visible tabs without requiring the nick to be online. */
    public void addStoredConversation(String channel) {
        if (channel == null || channel.isEmpty() || hasChannel(channel))
            return;
        List<String> channels;
        synchronized (this) {
            channels = mChannels == null ? new ArrayList<>() : new ArrayList<>(mChannels);
        }
        channels.add(channel);
        setChannels(channels);
        capturePrivateConversationIdentity(channel);
    }

    /** Removes a locally opened query, such as a service conversation. */
    public void removeStoredConversation(String channel) {
        if (channel == null || channel.isEmpty())
            return;
        List<String> channels;
        synchronized (this) {
            channels = mChannels == null ? new ArrayList<>() : new ArrayList<>(mChannels);
        }
        boolean removed = false;
        for (int i = channels.size() - 1; i >= 0; --i) {
            if (channel.equalsIgnoreCase(channels.get(i))) {
                channels.remove(i);
                removed = true;
            }
        }
        if (removed)
            setChannels(channels);
    }

    /**
     * Closes a private query, including the chatlib entry that still uses an older nickname.
     *
     * The visible query is renamed when a user sends NICK, but chatlib 0.3.3 keeps the
     * original name in its joined-channel map. Calling leaveChannel with only the visible
     * name would therefore do nothing and leave the tab open.
     */
    public void closePrivateConversation(String channel, String reason) {
        if (channel == null || channel.isEmpty())
            return;
        // Locally opened queries are not necessarily present in chatlib's joined-channel map.
        // Remove the visible entry now; leaveChannel below still removes any backing chatlib entry.
        removeStoredConversation(channel);
        Map<String, String> aliases;
        synchronized (this) {
            aliases = new LinkedHashMap<>(mQueryNickAliases);
        }
        for (String target : PrivateConversationAliases.buildCloseTargets(aliases, channel))
            getApiInstance().leaveChannel(target, reason, null, null);
    }

    public void setChannels(List<String> channels) {
        // chatlib may emit a stale list immediately after NICK. Resolve aliases here so the
        // obsolete empty query cannot be recreated by that delayed callback.
        List<String> normalized = new ArrayList<>();
        synchronized (this) {
            for (String channel : channels) {
                String resolved = channel;
                String alias = channel == null ? null :
                        mQueryNickAliases.get(channel.toLowerCase(Locale.ROOT));
                if (alias != null)
                    resolved = alias;
                boolean duplicate = false;
                for (String existing : normalized) {
                    if (existing.equalsIgnoreCase(resolved)) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate)
                    normalized.add(resolved);
            }
        }
        Collections.sort(normalized, String::compareToIgnoreCase);
        synchronized (this) {
            mChannels = normalized;
        }
        capturePrivateConversationIdentities(normalized);
        if (getApiInstance() instanceof ServerConnectionApi) {
            ServerConnectionData data =
                    ((ServerConnectionApi) getApiInstance()).getServerConnectionData();
            List<String> privateNicks = new ArrayList<>();
            for (String name : normalized) {
                if (name != null && !name.isEmpty() &&
                        !data.getSupportList().getSupportedChannelTypes().contains(name.charAt(0))
                        && !data.getSupportList().getCaseMapping().equals(name, data.getUserNick()))
                    privateNicks.add(name);
            }
            mMonitoredUsers.setPrivateConversationNicks(data, privateNicks);
        }
        synchronized (mChannelsListeners) {
            mManager.notifyChannelListChanged(this, normalized);
            mManager.saveAutoconnectListAsync();
            List<ChannelListChangeListener> listeners = new ArrayList<>(mChannelsListeners);
            for (ChannelListChangeListener listener : listeners)
                listener.onChannelListChanged(this, normalized);
        }
    }

    public boolean isExpandedInDrawer() {
        synchronized (this) {
            return mExpandedInDrawer;
        }
    }

    public void setExpandedInDrawer(boolean expanded) {
        synchronized (this) {
            mExpandedInDrawer = expanded;
        }
    }

    public NotificationManager.ConnectionManager getNotificationManager() {
        return mNotificationData;
    }

    public String getUserNick() {
        return ((ServerConnectionApi) getApiInstance()).getServerConnectionData().getUserNick();
    }

    public ChatUIData getChatUIData() {
        return mChatUIData;
    }

    public void addOnChannelInfoChangeListener(InfoChangeListener listener) {
        synchronized (mInfoListeners) {
            mInfoListeners.add(listener);
        }
    }

    public void removeOnChannelInfoChangeListener(InfoChangeListener listener) {
        synchronized (mInfoListeners) {
            mInfoListeners.remove(listener);
        }
    }

    public void addOnChannelListChangeListener(ChannelListChangeListener listener) {
        synchronized (mChannelsListeners) {
            mChannelsListeners.add(listener);
        }
    }

    public void removeOnChannelListChangeListener(ChannelListChangeListener listener) {
        synchronized (mChannelsListeners) {
            mChannelsListeners.remove(listener);
        }
    }

    private void notifyInfoChanged() {
        List<InfoChangeListener> listeners;
        synchronized (mInfoListeners) {
            listeners = new ArrayList<>(mInfoListeners);
        }
        for (InfoChangeListener listener : listeners)
            listener.onConnectionInfoChanged(this);
        mManager.notifyConnectionInfoChanged(this);
    }

    private Runnable mReconnectRunnable = () -> {
        mReconnectQueueTime = -1L;
        if (!AppSettings.isReconnectEnabled() || (AppSettings.isReconnectWiFiOnly() &&
                !ServerConnectionManager.isWifiConnected(mManager.getContext())))
            return;
        this.connect();
    };

    public interface InfoChangeListener {
        void onConnectionInfoChanged(ServerConnectionInfo connection);
    }

    public interface ChannelListChangeListener {
        void onChannelListChanged(ServerConnectionInfo connection, List<String> newChannels);
    }

}
