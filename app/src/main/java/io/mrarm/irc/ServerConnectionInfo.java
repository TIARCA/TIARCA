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
import java.util.concurrent.ConcurrentHashMap;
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
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.PrivateHistoryRouter;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import io.mrarm.irc.irc.PrivateAccountReconnectPolicy;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.NumericReplyException;
import io.mrarm.chatlib.irc.handlers.WhoisCommandHandler;
import io.mrarm.irc.irc.WhoXAccountHandler;
import io.mrarm.irc.irc.WhowasCommandHandler;
import io.mrarm.irc.irc.MonitoredUsersManager;
import io.mrarm.irc.irc.PrivateQuitCommandHandler;
import io.mrarm.irc.irc.ServiceMessageCommandHandler;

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
    private enum ConnectionState {IDLE,CONNECTING,CONNECTED,DISCONNECTING,CLOSED}
    private ConnectionState mState=ConnectionState.IDLE;
    private boolean mUserDisconnectRequest;
    private long mRetryAt=-1L;
    private boolean mRetryFallback;
    private boolean mNetworkAvailable=true;
    private NotificationManager.ConnectionManager mNotificationData;
    private UserAutoRunCommandHelper mAutoRunHelper;
    private final List<InfoChangeListener> mInfoListeners = new ArrayList<>();
    private final List<ChannelListChangeListener> mChannelsListeners = new ArrayList<>();
    private int mCurrentReconnectAttempt;
    private final ConnectionDiagnostics mConnectionDiagnostics = new ConnectionDiagnostics();
    private int mActiveAddressIndex = 0;
    /** Number of alternative endpoints tried immediately in the current failover round. */
    private int mEndpointFailoverAttempts = 0;
    int mChatLogStorageUpdateCounter = 0;
    private final ChatUIData mChatUIData = new ChatUIData();
    private final Set<String> mServiceNicks = new LinkedHashSet<>();
    /** Old query nick -> current nick, for stale channel-list callbacks after NICK. */
    private final Map<String, String> mQueryNickAliases = new LinkedHashMap<>();
    /** Session tokens that keep a WHOIS-verified same-identity alias across incoming PVTs. */
    private final Map<String, Object> mVerifiedPrivateAliasSessions = new LinkedHashMap<>();
    private final Map<String, PendingPrivateOpen> mPendingPrivateOpens = new LinkedHashMap<>();
    // One reconciliation per observed session/identity revision, not per PVT message.
    private final Map<String, PrivateOpenCheck> mPrivateOpenChecks = new LinkedHashMap<>();

    private static final class PendingPrivateOpen {
        final String nick;
        final List<String> candidates;
        final long epoch, generation, revision;
        final Object token;
        final boolean alreadyVisible;
        final List<Runnable> callbacks = new ArrayList<>();
        final List<Runnable> newTabCallbacks = new ArrayList<>();
        final Map<String,Object> verifiedOnlineCandidates = new ConcurrentHashMap<>();
        PendingPrivateOpen(String nick, List<String> candidates, long epoch, Object token,
                           boolean alreadyVisible) {
            this.nick=nick; this.candidates=candidates; this.epoch=epoch; this.token=token;
            this.alreadyVisible=alreadyVisible;
            generation=IdentityArchive.generation(); revision=IdentityArchive.moderationRevision();
        }
    }
    /** Private nicks already WHOISed on this transport connection. */
    private volatile long mPrivateTransportEpoch;
    private PrivateHistoryRouter mPrivateHistoryRouter;
    private static final java.util.concurrent.ExecutorService PRIVATE_ROUTE_WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread thread=new Thread(r,"PrivateRoute");
                thread.setDaemon(true);
                return thread;
            });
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

    public void connect() {connect(false);}

    /** Service recovery, endpoint failover and automatic network reconnection. */
    public void connectAutomatically() {connect(true);}

    private synchronized void connect(boolean automatic) {
        synchronized(io.mrarm.irc.identity.IdentityArchiveImport.connectionGate()) {
            if(io.mrarm.irc.identity.IdentityArchiveImport.importing())return;
            connectWhileAvailable(automatic);
        }
    }

    private void connectWhileAvailable(boolean automatic) {
        if(mState!=ConnectionState.IDLE||(automatic&&mUserDisconnectRequest))return;
        if(!automatic){
            io.mrarm.irc.irc.AwayResumeState.clear(mManager.getContext(),getUUID());
            mCurrentReconnectAttempt=0;
            mEndpointFailoverAttempts=0;
        }
        cancelRetry();
        mState=ConnectionState.CONNECTING;
        mPrivateTransportEpoch++;
        mPendingPrivateOpens.clear();
        mPrivateOpenChecks.clear();
        if(mPrivateHistoryRouter!=null)mPrivateHistoryRouter.reset();
        mUserDisconnectRequest=false;

        List<String> fallbackAddresses = mServerConfig.getConnectionAddresses();
        if (!fallbackAddresses.isEmpty()) {
            mActiveAddressIndex = mActiveAddressIndex % fallbackAddresses.size();
            String activeAddress = fallbackAddresses.get(mActiveAddressIndex);
            mConnectionRequest.setServerAddress(activeAddress, mServerConfig.port);
        }

        IRCConnection connection = null;
        boolean createdNewConnection = false;
        if (mApi == null || !(mApi instanceof IRCConnection)) {
            connection = new IRCConnection();
            ServerConfigManager configManager = ServerConfigManager.getInstance(mManager.getContext());
            SQLiteMessageStorageApi storage=new SQLiteMessageStorageApi(configManager.getServerChatLogDir(getUUID()));
            io.mrarm.irc.identity.PrivateHistoryRouter router=new io.mrarm.irc.identity.PrivateHistoryRouter(
                    mManager.getContext(),connection.getServerConnectionData(),this::getIdentityArchiveNetwork,getUUID().toString());
            mPrivateHistoryRouter=router;
            storage.setPrivateHistoryRouter(router::capture);
            storage.setPrivateHistoryListeners(scope->{
                try {
                    io.mrarm.irc.identity.PrivateHistoryManager.propagateProtection(mManager.getContext(),getUUID(),scope);
                }
                catch(RuntimeException e) {Log.w("ServerConnectionInfo","Unable to retain private identity",e);}
            },owners->io.mrarm.irc.identity.PrivateHistoryManager.reconcile(mManager.getContext(),getUUID(),owners));
            storage.setChannelInventoryListener(channels->
                    io.mrarm.irc.identity.PrivateHistoryManager.reconcileChannels(mManager.getContext(),getUUID(),channels));
            connection.getServerConnectionData().setMessageStorageApi(storage);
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
            ServerConnectionData monitoredConnectionData = connection.getServerConnectionData();
            // WHOWAS must be installed before the network thread starts so replies are
            // structured regardless of whether the command came from the menu or /WHOWAS.
            WhowasCommandHandler.getOrInstall(monitoredConnectionData).setCallerIdListener(
                    nick -> NotificationManager.getInstance().processCallerIdRequest(this, nick));
            monitoredConnectionData.setPrivateLocalEchoListener(nick -> {
                if (isKnownServiceNick(nick)) return null;
                if (monitoredConnectionData.getIdentityCache().get(nick)!=null)
                    clearPrivateAliasForIncoming(nick);
                boolean pending=beginPrivateOpen(nick);
                ensurePrivateConversationVisible(nick);
                return pending ? () -> resolvePrivateOpen(nick) : null;
            });
            monitoredConnectionData.setPrivateNickChangeListener((oldNick,newNick) -> {
                if(!isKnownServiceNick(oldNick)&&hasOpenConversation(oldNick)) {
                    Runnable transition=router.capturePrivateNickChange(oldNick,newNick);
                    if(transition!=null)storage.queuePrivateTransition(transition);
                    followIdentityPrivateNickChange(oldNick,newNick);
                }
            });
            connection.getUserInfoApi().subscribeNickChanges((info, oldNick, newNick) -> {
                renameServiceNick(oldNick, newNick);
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
            connection.addDisconnectListener(this::notifyDisconnected);
            createdNewConnection = true;
        } else {
            connection = (IRCConnection) mApi;
        }

        IRCConnection fConnection = connection;
        configureIdentityNetwork(connection.getServerConnectionData());
        io.mrarm.irc.irc.AwayStateManager.get(this).attachTo(connection);
        connection.getServerConnectionData().setPassiveIdentityObserver(
                io.mrarm.irc.identity.IdentityCollector.forNetwork(mManager.getContext(),
                        this::getIdentityArchiveNetwork,
                        connection.getServerConnectionData().getIdentityCache()));

        List<String> rejoinChannels = getChannels();

        recordConnectionEvent(connection, "attempt",
                mManager.getContext().getString(R.string.connection_event_attempt,
                        connectionEndpoint()), null);
        if(createdNewConnection)setApi(connection);
        connection.connect(mConnectionRequest, (Void v) -> {
            // Reset old channel/nickname tables once; identity-owned private rows survive.
            if(fConnection.getMessageStorageApi() instanceof SQLiteMessageStorageApi) {
                ((SQLiteMessageStorageApi)fConnection.getMessageStorageApi()).resetLegacyHistories(
                        count->{if(count>0)Log.i("ServerConnectionInfo","Removed legacy message tables: "+count);},
                        error->Log.w("ServerConnectionInfo","Legacy history cleanup incomplete",error));
            }
            synchronized (this) {
                if(mState!=ConnectionState.CONNECTING||mApi!=fConnection)return;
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
            fConnection.joinChannels(joinChannels, ignored ->
                    reconcilePrivateConversationsAfterReconnect(fConnection,rejoinChannels,joinChannels),null);

        }, (Exception e) -> {
            if (ConnectionDiagnostics.classify(e) == ConnectionDiagnostics.Failure.CERTIFICATE_REJECTED) {
                Log.d("ServerConnectionInfo", "User rejected the certificate");
                synchronized (this) {
                    if(mApi==fConnection&&mState==ConnectionState.CONNECTING){
                        mUserDisconnectRequest=true;
                        io.mrarm.irc.irc.AwayResumeState.clear(mManager.getContext(),getUUID());
                    }
                }
            }
            notifyDisconnected(fConnection, e);
        });

    }

    private synchronized void disconnect(boolean userExecutedQuit) {
        mUserDisconnectRequest=true;
        io.mrarm.irc.irc.AwayResumeState.clear(mManager.getContext(),getUUID());
        mConnectionDiagnostics.clear();
        cancelRetry();
        if(mState==ConnectionState.CLOSED||mState==ConnectionState.DISCONNECTING)return;
        if(mState==ConnectionState.IDLE){notifyFullyDisconnected();return;}
        boolean registered=mState==ConnectionState.CONNECTED;
        mState=ConnectionState.DISCONNECTING;
        IRCConnection connection=(IRCConnection)mApi;
        if(!registered||userExecutedQuit)connection.disconnect(true);
        else connection.quit(AppSettings.getDefaultQuitMessage(),null,error->connection.disconnect(false));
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

    private synchronized void notifyDisconnected(IRCConnection connection,Exception reason) {
        if(mApi!=connection||mState==ConnectionState.IDLE||mState==ConnectionState.CLOSED)return;
        boolean registered=mState==ConnectionState.CONNECTED;
        boolean disconnecting=mState==ConnectionState.DISCONNECTING;
        mPrivateTransportEpoch++;
        mPrivatePresenceHandler.post(()->{
            for(Runnable task:mPendingPrivateOffline.values())mPrivatePresenceHandler.removeCallbacks(task);
            mPendingPrivateOffline.clear();
        });
        mMonitoredUsers.onDisconnected();
        ConnectionDiagnostics.Failure failure=ConnectionDiagnostics.classify(reason);
        if(!disconnecting&&(!mUserDisconnectRequest||failure==ConnectionDiagnostics.Failure.CERTIFICATE_REJECTED)){
            android.content.Context context=mManager.getContext();
            String detail=context.getString(failure.messageRes);
            if(failure==ConnectionDiagnostics.Failure.UNKNOWN&&reason!=null)
                detail+=" ("+reason.getClass().getSimpleName()+")";
            recordConnectionEvent(connection,"failure."+failure.name(),
                    context.getString(registered?R.string.connection_event_lost:
                            R.string.connection_event_failed,connectionEndpoint(),detail),reason);
        }
        if(mAutoRunHelper!=null)mAutoRunHelper.cancelUserCommandExecution();
        if(disconnecting){notifyFullyDisconnected();return;}
        setConnected(false);
        if(mUserDisconnectRequest||mState!=ConnectionState.IDLE)return;
        List<String> addresses=mServerConfig.getConnectionAddresses();
        if(addresses.size()>1){
            mActiveAddressIndex=(mActiveAddressIndex+1)%addresses.size();
            if(mEndpointFailoverAttempts<addresses.size()-1){
                mEndpointFailoverAttempts++;
                recordConnectionEvent(connection,"fallback",
                        mManager.getContext().getString(R.string.connection_event_fallback),null);
                scheduleRetry(0,true);
                return;
            }
        }
        mEndpointFailoverAttempts=0;
        int delay=mManager.getReconnectDelay(mCurrentReconnectAttempt);
        if(delay<0)return;
        mCurrentReconnectAttempt++;
        if(!AppSettings.isReconnectWiFiOnly()||ServerConnectionManager.isWifiConnected(mManager.getContext()))
            recordConnectionEvent(connection,"retry.delayMs="+delay,
                    mManager.getContext().getString(R.string.connection_event_retry,(delay+999L)/1000L),null);
        scheduleRetry(delay,false);
    }

    private void notifyFullyDisconnected() {
        mState=ConnectionState.IDLE;
        cancelRetry();
        notifyInfoChanged();
        mManager.notifyConnectionFullyDisconnected(this);
    }

    private void cancelRetry(){
        mRetryAt=-1;
        mRetryFallback=false;
        mReconnectHandler.removeCallbacks(mReconnectRunnable);
    }

    private void scheduleRetry(long delay,boolean fallback){
        cancelRetry();
        mRetryAt=android.os.SystemClock.elapsedRealtime()+delay;
        mRetryFallback=fallback;
        mReconnectHandler.postDelayed(mReconnectRunnable,delay);
    }

    public synchronized void close() {
        if(mState==ConnectionState.CLOSED)return;
        mState=ConnectionState.CLOSED;
        cancelRetry();
        mPrivateTransportEpoch++;
        if(mApi instanceof IRCConnection)((IRCConnection)mApi).dispose();
        if (getApiInstance() != null) {
            MessageStorageApi m = getApiInstance().getMessageStorageApi();
            if (m != null && m instanceof SQLiteMessageStorageApi)
                ((SQLiteMessageStorageApi) m).close();
            ServerConnectionData connectionData = ((ServerConnectionApi) getApiInstance())
                    .getServerConnectionData();
            connectionData.setMessageStorageApi(new StubMessageStorageApi());
            connectionData.setChannelDataStorage(null);
        }
        if (mSQLiteMiscStorage != null) {
            SQLiteMiscStorage storage = mSQLiteMiscStorage;
            mSQLiteMiscStorage = null;
            storage.close();
        }
    }

    public synchronized void notifyConnectivityChanged(boolean hasAnyConnectivity,boolean hasWifi){
        mNetworkAvailable=hasAnyConnectivity;
        mReconnectHandler.removeCallbacks(mReconnectRunnable);
        if(mState!=ConnectionState.IDLE||mUserDisconnectRequest||!hasAnyConnectivity)return;
        if(mRetryFallback){mReconnectHandler.post(mReconnectRunnable);return;}
        if(!AppSettings.isReconnectEnabled()||(AppSettings.isReconnectWiFiOnly()&&!hasWifi))return;
        if(AppSettings.isReconnectOnConnectivityChangeEnabled())connectAutomatically();
        else if(mRetryAt>=0)mReconnectHandler.postDelayed(mReconnectRunnable,
                Math.max(0,mRetryAt-android.os.SystemClock.elapsedRealtime()));
    }

    public UUID getUUID() {
        return mServerConfig.uuid;
    }

    public ServerConfigData getServerConfig() { return mServerConfig; }

    public MonitoredUsersManager getMonitoredUsersManager() { return mMonitoredUsers; }

    public String getName() {
        return mServerConfig.name;
    }

    public boolean shouldHideJoinPartMessages() {
        return mServerConfig.shouldHideJoinPartMessages();
    }

    private void configureIdentityNetwork(io.mrarm.chatlib.irc.ServerConnectionData data) {
        data.setNetworkSupportListener(this::onReportedIdentityNetwork);
        String catalog=io.mrarm.irc.identity.IrcNetworkCatalog.networkForProfile(
                mManager.getContext(),mServerConfig.name);
        if ((mServerConfig.network==null||mServerConfig.network.trim().isEmpty())&&!catalog.isEmpty()) {
            mServerConfig.network=catalog;
            persistIdentityNetwork();
        }
    }

    private void onReportedIdentityNetwork(String reported) {
        String normalized=io.mrarm.irc.identity.IdentityNetworkResolver.normalize(reported);
        if(normalized.isEmpty())return;
        String known=io.mrarm.irc.identity.IdentityNetworkResolver.normalize(mServerConfig.network);
        if(known.isEmpty()) {
            mServerConfig.network=reported.trim();
            persistIdentityNetwork();
        }
        // A nonmatching saved mapping is intentionally retained. The resolver returns
        // unresolved until the user reviews the conflict in server settings.
        notifyInfoChanged();
    }

    /** Stable logical network namespace; empty means no safe durable IEv2 scope yet. */
    public String getIdentityArchiveNetwork() {
        String reported=null;
        if(mApi instanceof IRCConnection)
            reported=((IRCConnection)mApi).getServerConnectionData().getSupportList().getNetwork();
        String catalog=io.mrarm.irc.identity.IrcNetworkCatalog.networkForProfile(
                mManager.getContext(),mServerConfig.name);
        io.mrarm.irc.identity.IdentityNetworkResolver.Result result=
                io.mrarm.irc.identity.IdentityNetworkResolver.resolve(reported,mServerConfig.network,catalog);
        return result.namespace;
    }

    public boolean needsIdentityNetworkAssociation() {
        if(isConnected()&&mApi instanceof IRCConnection) {
            String reported=((IRCConnection)mApi).getServerConnectionData().getSupportList().getNetwork();
            io.mrarm.irc.identity.IdentityNetworkResolver.Result result=
                    io.mrarm.irc.identity.IdentityNetworkResolver.resolve(reported,mServerConfig.network,
                            io.mrarm.irc.identity.IrcNetworkCatalog.networkForProfile(
                                    mManager.getContext(),mServerConfig.name));
            return !result.resolved();
        }
        return false;
    }

    public boolean hasIdentityNetworkConflict() {
        if(!isConnected()||!(mApi instanceof IRCConnection))return false;
        String reported=((IRCConnection)mApi).getServerConnectionData().getSupportList().getNetwork();
        return io.mrarm.irc.identity.IdentityNetworkResolver.resolve(reported,mServerConfig.network,
                io.mrarm.irc.identity.IrcNetworkCatalog.networkForProfile(
                        mManager.getContext(),mServerConfig.name)).conflict();
    }

    public void setIdentityNetworkAssociation(String network) {
        mServerConfig.network=network==null||network.trim().isEmpty()?null:network.trim();
        persistIdentityNetwork();
        notifyInfoChanged();
    }

    private void persistIdentityNetwork() {
        try { ServerConfigManager.getInstance(mManager.getContext()).saveServerConfiguration(mServerConfig); }
        catch(java.io.IOException error) { Log.w("ServerConnectionInfo","Could not save IRC network association",error); }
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
        if(mPrivateHistoryRouter!=null)mPrivateHistoryRouter.forget(nick);
        mMonitoredUsers.notePrivateQuit(data, nick);
        cancelPendingPrivateOffline(nick);
        boolean enabled = ChatSettings.shouldShowPrivatePresenceEvents();
        if (!enabled || data.getSupportList().getCaseMapping().equals(nick, data.getUserNick()))
            return;
        String target = findOpenPrivateConversation(nick, data);
        if (target == null) return;
        io.mrarm.chatlib.dto.MessageSenderInfo info =
                new io.mrarm.chatlib.dto.MessageSenderInfo(nick, sender.getUser(), sender.getHost(),
                        null, null);
        storePrivatePresence(target, new io.mrarm.chatlib.dto.MessageInfo.Builder(
                info, reason, io.mrarm.chatlib.dto.MessageInfo.MessageType.QUIT).build());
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
    public boolean hasOpenConversation(String nick) {return hasChannel(nick);}

    /** Ensure an incoming or locally echoed PVT has a visible tab after routing settles. */
    public void ensurePrivateConversationVisible(String nick) {
        if (nick == null || nick.isEmpty() || isKnownServiceNick(nick))
            return;
        ChatApi api=getApiInstance();
        if (api instanceof ServerConnectionApi && !isPrivateConversationName(nick)) return;
        if (!(api instanceof ServerConnectionApi) && "#&+!".indexOf(nick.charAt(0)) >= 0) return;
        synchronized (this) {
            PendingPrivateOpen opening = mPendingPrivateOpens.get(nick.toLowerCase(Locale.ROOT));
            if (opening != null) {
                opening.callbacks.add(() -> addStoredConversation(nick));
                return;
            }
        }
        addStoredConversation(nick);
    }

    /** Keep a prospective query out of the visible list until identity routing finishes. */
    public boolean beginPrivateOpen(String nick) {
        ChatApi api=getApiInstance();
        if (!(api instanceof IRCConnection) || !isConnected() || nick==null || nick.isEmpty()
                || isKnownServiceNick(nick)) return false;
        ServerConnectionData data=((IRCConnection)api).getServerConnectionData();
        Object token, observation;
        synchronized(data.getIdentityCache()) {
            token=data.getIdentityCache().privateSessionToken(nick);
            observation=data.getIdentityCache().get(nick);
        }
        if(token==null||observation==null) {
            privateRouteLog(nick,"skipped no_live_identity");
            return false;
        }
        synchronized(this) {
            String key=nick.toLowerCase(Locale.ROOT);
            if(mQueryNickAliases.containsKey(key)
                    &&PrivateConversationAliases.sameVerifiedSession(
                    mVerifiedPrivateAliasSessions.get(key),token))return false;
            if(mPendingPrivateOpens.containsKey(key))return false;
            boolean alreadyVisible=hasChannel(nick);
            long generation=IdentityArchive.generation(), revision=IdentityArchive.moderationRevision();
            List<String> candidates=new ArrayList<>();
            if(mChannels!=null)for(String old:mChannels)
                if(!data.getSupportList().getCaseMapping().equals(old,nick)
                        &&isPrivateConversationName(old)&&!isKnownServiceNick(old))candidates.add(old);
            if(candidates.isEmpty())return false;
            PrivateOpenCheck checked=mPrivateOpenChecks.get(key);
            if(alreadyVisible&&checked!=null&&checked.matches(token,observation,generation,revision,candidates))return false;
            PendingPrivateOpen pending=new PendingPrivateOpen(nick,candidates,mPrivateTransportEpoch,token,alreadyVisible);
            mPendingPrivateOpens.put(key,pending);
            mPrivateOpenChecks.put(key,new PrivateOpenCheck(token,observation,generation,revision,candidates));
            privateRouteLog(nick,"start candidates="+candidates.size()+" alreadyVisible="+alreadyVisible);
            mPrivatePresenceHandler.postDelayed(()->finishPrivateOpen(pending,null),16000);
            return true;
        }
    }

    private boolean privateOpenCurrent(PendingPrivateOpen pending, IRCConnection api) {
        synchronized(this) {
            return mPendingPrivateOpens.get(pending.nick.toLowerCase(Locale.ROOT))==pending
                    && mPrivateTransportEpoch==pending.epoch && mApi==api && isConnected()
                    && IdentityArchive.generation()==pending.generation
                    && IdentityArchive.moderationRevision()==pending.revision
                    && api.getServerConnectionData().getIdentityCache().privateSessionToken(pending.nick)==pending.token;
        }
    }

    private void privateRouteLog(String nick,String detail) {
        DiagnosticLog.d(mManager.getContext(), "PVT_ROUTE", () ->
                DiagnosticLog.pseudonym("pvt", nick) + " " + detail);
    }

    /** Resolve on the storage worker, not the IRC reader or the UI thread. */
    public void resolvePrivateOpen(String nick) {
        final PendingPrivateOpen pending;
        synchronized(this) { pending=mPendingPrivateOpens.get(nick.toLowerCase(Locale.ROOT)); }
        if(pending==null)return;
        ChatApi current=getApiInstance();
        if(!(current instanceof IRCConnection)) {finishPrivateOpen(pending,null);return;}
        IRCConnection api=(IRCConnection)current;
        SQLiteMessageStorageApi storage=(SQLiteMessageStorageApi)api.getMessageStorageApi();
        PRIVATE_ROUTE_WORKER.execute(()->{
            try {
                if(!privateOpenCurrent(pending,api)){finishPrivateOpen(pending,null);return;}
                PrivateHistoryScope target=storage.getPrivateHistoryScope(nick).get();
                List<String> matches=new ArrayList<>();
                if(target!=null&&!target.owner.startsWith("session/"))for(String old:pending.candidates) {
                    PrivateHistoryScope previous=storage.getPrivateHistoryScope(old).get();
                    if(PrivateOpenIdentity.same(target,previous))matches.add(old);
                }
                privateRouteLog(nick,"identity matches="+matches.size()
                        +" targetResolved="+(target!=null&&!target.owner.startsWith("session/")));
                if(matches.isEmpty()||!privateOpenCurrent(pending,api)){finishPrivateOpen(pending,null);return;}
                // Multiple historical nicknames may already have their own duplicate tabs.
                // Reuse only a candidate confirmed absent, or freshly WHOIS-verified as the
                // same stable identity while its session token remains unchanged.
                List<String> reusable=Collections.synchronizedList(new ArrayList<>());
                AtomicInteger remaining=new AtomicInteger(matches.size());
                for(String old:matches) {
                    Runnable done=()->{
                        if(remaining.decrementAndGet()==0)
                            finishPrivateOpen(pending,new ArrayList<>(reusable));
                    };
                    api.sendWhois(old,info->{
                        privateRouteLog(old,"candidate online");
                        ServerConnectionData liveData=api.getServerConnectionData();
                        if(info==null||!liveData.getSupportList().getCaseMapping().equals(old,info.getNick())
                                ||info.getUser()==null||info.getHost()==null
                                ||!privateOpenCurrent(pending,api)) {done.run();return;}
                        liveData.getIdentityCache().note(old,info.getUser(),info.getHost(),
                                info.getLoggedInAsAccount()==null?"*":info.getLoggedInAsAccount());
                        Object candidateToken=liveData.getIdentityCache().privateSessionToken(old);
                        java.util.function.Supplier<PrivateHistoryScope> captured=mPrivateHistoryRouter==null
                                ?null:mPrivateHistoryRouter.captureVerifiedPeer(old);
                        if(candidateToken==null||captured==null) {done.run();return;}
                        PRIVATE_ROUTE_WORKER.execute(()->{
                            try {
                                PrivateHistoryScope confirmed=captured.get();
                                Object currentToken=liveData.getIdentityCache().privateSessionToken(old);
                                if(PrivateOpenIdentity.sameVerifiedLivePeer(target,confirmed,candidateToken,currentToken)
                                        &&privateOpenCurrent(pending,api)) {
                                    pending.verifiedOnlineCandidates.put(old,candidateToken);
                                    reusable.add(old);
                                }
                            } catch(RuntimeException ignored) {
                                // An unavailable or stale identity stays separate.
                            } finally {done.run();}
                        });
                    },error->{
                        if(error instanceof NumericReplyException
                                && ((NumericReplyException)error).getErrorCommandId()==WhoisCommandHandler.ERR_NOSUCHNICK
                                && privateOpenCurrent(pending,api)
                                && api.getServerConnectionData().getIdentityCache().get(old)==null)
                            reusable.add(old);
                        privateRouteLog(old,"candidate whois="
                                +(error instanceof NumericReplyException
                                  ? Integer.toString(((NumericReplyException)error).getErrorCommandId())
                                  : "other"));
                        done.run();
                    });
                }
            } catch(Exception e) {
                privateRouteLog(nick,"routing error="+e.getClass().getSimpleName());
                Log.w("ServerConnectionInfo","Private identity routing failed",e);
                finishPrivateOpen(pending,null);
            }
        });
    }

    private void finishPrivateOpen(PendingPrivateOpen pending,List<String> reusable) {
        List<Runnable> callbacks;
        ChatApi api;
        synchronized(this) {
            String key=pending.nick.toLowerCase(Locale.ROOT);
            if(mPendingPrivateOpens.get(key)!=pending)return;
            api=mApi;
            boolean merged=false;
            if(reusable!=null && api instanceof IRCConnection
                    && privateOpenCurrent(pending,(IRCConnection)api)
                    && (!pending.alreadyVisible || hasChannel(pending.nick))) {
                for(String old:reusable) {
                    if(hasChannel(old) && ((IRCConnection)api).getServerConnectionData()
                            .getIdentityCache().get(old)==null) {
                        followIdentityPrivateNickChange(old,pending.nick,false);
                        merged=true;
                    } else if(hasChannel(old) && pending.verifiedOnlineCandidates.containsKey(old)
                            && ((IRCConnection)api).getServerConnectionData().getIdentityCache()
                            .privateSessionToken(old)==pending.verifiedOnlineCandidates.get(old)) {
                        mVerifiedPrivateAliasSessions.put(old.toLowerCase(Locale.ROOT),
                                pending.verifiedOnlineCandidates.get(old));
                        followIdentityPrivateNickChange(old,pending.nick,false);
                        merged=true;
                    }
                }
            }
            privateRouteLog(pending.nick,"finish result="+(merged?"merged":
                    reusable==null?"not_resolved":"no_verified_match")
                    +" candidates="+(reusable==null?0:reusable.size()));
            mPendingPrivateOpens.remove(key);
            callbacks=new ArrayList<>(pending.callbacks);
            // A script must not acquire ownership of a user's already-open PVT.
            if(!merged && !pending.alreadyVisible)callbacks.addAll(pending.newTabCallbacks);
        }
        if(api instanceof IRCConnection && pending.epoch==mPrivateTransportEpoch)
            setChannels(((IRCConnection)api).getServerConnectionData().getJoinedChannelList());
        if(api==getApiInstance() && pending.epoch==mPrivateTransportEpoch)
            for(Runnable callback:callbacks)callback.run();
    }

    /** Successful script sends may complete before the identity decision. */
    public void whenNewPrivateTabVisible(String nick,Runnable callback) {
        synchronized(this) {
            PendingPrivateOpen pending=mPendingPrivateOpens.get(nick.toLowerCase(Locale.ROOT));
            if(pending!=null) {
                if(!pending.alreadyVisible)pending.newTabCallbacks.add(callback);
                return;
            }
            for(String alias:mQueryNickAliases.values())
                if(nick.equalsIgnoreCase(alias))return;
            if(!hasChannel(nick))return;
        }
        callback.run();
    }

    /** Explicit, validated alias; never guess from a difference between two tab lists. */
    public synchronized String resolveOpenPrivateAlias(String nick) {
        String resolved=PrivateConversationAliases.resolve(mQueryNickAliases,nick);
        return resolved!=null&&hasChannel(resolved)?resolved:null;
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
            return mState==ConnectionState.CONNECTED;
        }
    }

    public void setConnected(boolean connected) {
        synchronized (this) {
            mState=connected?ConnectionState.CONNECTED:ConnectionState.IDLE;
        }
        notifyInfoChanged();
    }

    public boolean isConnecting() {
        synchronized (this) {
            return mState==ConnectionState.CONNECTING;
        }
    }

    public boolean isDisconnecting() {
        synchronized (this) {
            return mState==ConnectionState.DISCONNECTING;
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

    private void reconcilePrivateConversationsAfterReconnect(IRCConnection connection,
            List<String> previousChannels,List<String> joinedChannels) {
        if(previousChannels==null)return;
        long epoch=mPrivateTransportEpoch;
        ServerConnectionData data=connection.getServerConnectionData();
        SQLiteMessageStorageApi storage=(SQLiteMessageStorageApi)connection.getMessageStorageApi();
        for(String nick:previousChannels) {
            if(!isPrivateConversationName(nick)||!hasOpenConversation(nick)||isKnownServiceNick(nick))continue;
            connection.sendWhois(nick,info->{
                if(epoch!=mPrivateTransportEpoch||!isConnected()||!hasOpenConversation(nick)
                        ||info==null||!data.getSupportList().getCaseMapping().equals(nick,info.getNick())
                        ||info.getUser()==null||info.getHost()==null)return;
                data.getIdentityCache().note(nick,info.getUser(),info.getHost(),
                        info.getLoggedInAsAccount()==null?"*":info.getLoggedInAsAccount());
                java.util.function.Supplier<PrivateHistoryScope> captured=mPrivateHistoryRouter.captureVerifiedPeer(nick);
                if(captured!=null)storage.queuePrivateTransition(()->{
                    if(epoch==mPrivateTransportEpoch){
                        captured.get();storage.refreshPrivateHistory(nick);
                        synchronized(this) {mPrivateOpenChecks.remove(nick.toLowerCase(Locale.ROOT));}
                        if(beginPrivateOpen(nick))resolvePrivateOpen(nick);
                    }
                });
            },error->{
                if(epoch==mPrivateTransportEpoch&&isConnected()&&hasOpenConversation(nick)
                        &&error instanceof NumericReplyException
                        &&((NumericReplyException)error).getErrorCommandId()==WhoisCommandHandler.ERR_NOSUCHNICK
                        &&mPrivateHistoryRouter.restoreOfflineView(nick))
                    storage.refreshPrivateHistory(nick);
            });
        }
        WhoXAccountHandler handler=getWhoXAccountHandler();
        if(handler!=null)
            reconcileIdentityPrivateTargets(connection,handler,previousChannels,joinedChannels);
    }

    /** A real incoming PVT from a reused old nickname is a new query, not an
     * alias of the previous occupant's renamed tab. */
    public boolean clearPrivateAliasForIncoming(String nick) {
        if(nick==null)return false;
        synchronized(this) {
            String key=nick.toLowerCase(Locale.ROOT);
            Object verified=mVerifiedPrivateAliasSessions.get(key);
            ChatApi api=mApi;
            if(verified!=null&&api instanceof ServerConnectionApi
                    &&PrivateConversationAliases.sameVerifiedSession(verified,
                    ((ServerConnectionApi)api).getServerConnectionData()
                            .getIdentityCache().privateSessionToken(nick)))return false;
            mVerifiedPrivateAliasSessions.remove(key);
            if(mQueryNickAliases.remove(key)==null)return false;
            return true;
        }
    }

    /** Reconcile the live target of an open PVT, not its stored history.
     * A fresh WHOX/WHOIS confirms which nickname currently owns an existing
     * account anchor. The same Identity Engine still decides storage ownership. */
    private boolean privateRouteCurrent(IRCConnection connection,String network,IRCCaseMapping mapping,long epoch,long generation) {
        return epoch==mPrivateTransportEpoch&&generation==IdentityArchive.generation()&&isConnected()
                &&connection==getApiInstance()
                &&network.equals(getIdentityArchiveNetwork())
                &&mapping==connection.getServerConnectionData().getSupportList().getCaseMapping();
    }

    private void reconcileIdentityPrivateTargets(IRCConnection connection,WhoXAccountHandler handler,
            List<String> previous,List<String> joined) {
        PrivateHistoryRouter router=mPrivateHistoryRouter;
        if(router==null)return;
        String network=getIdentityArchiveNetwork();
        IRCCaseMapping mapping=connection.getServerConnectionData().getSupportList().getCaseMapping();
        long epoch=mPrivateTransportEpoch,g=IdentityArchive.generation();
        List<String> queries=new ArrayList<>(),scan=new ArrayList<>();
        Map<String,String> owners=new LinkedHashMap<>();
        for(String nick:previous)if(isPrivateConversationName(nick)) {
            String owner=router.priorAccountOwner(nick,mapping);
            if(owner!=null) {queries.add(nick);owners.put(nick,owner);}
        }
        for(String channel:joined)if(channel!=null&&!channel.isEmpty()&&!isPrivateConversationName(channel)
                &&!scan.contains(channel))scan.add(channel);
        if(queries.isEmpty()||scan.isEmpty()||network.isEmpty())return;
        PRIVATE_ROUTE_WORKER.execute(()->{
            try {
                if(!privateRouteCurrent(connection,network,mapping,epoch,g))return;
                IdentityArchive archive=IdentityArchive.get(mManager.getContext());
                String identityPrefix=archive.archiveInstance()+"/identity/";
                Map<String,String> accounts=new LinkedHashMap<>();
                for(String nick:queries) {
                    String owner=owners.get(nick);
                    long identity=archive.consolidatedIdentityForOwner(owner);
                    if(identity<=0||!owner.startsWith(identityPrefix)
                            ||!network.equals(archive.consolidatedNetworkName(identity)))continue;
                    for(IdentityArchive.ConsolidatedValue value:archive.consolidatedValues(identity))
                        if(value.type==io.mrarm.irc.identity.IdentityArchiveV2Schema.VALUE_ACCOUNT)
                            accounts.put(nick,value.value);
                }
                if(accounts.isEmpty())return;
                Map<String,String> observed=new LinkedHashMap<>();
                AtomicInteger pending=new AtomicInteger(scan.size());
                java.util.concurrent.atomic.AtomicBoolean failed=new java.util.concurrent.atomic.AtomicBoolean();
                for(String channel:scan) {
                    if(!privateRouteCurrent(connection,network,mapping,epoch,g))return;
                    java.util.concurrent.atomic.AtomicBoolean finished=new java.util.concurrent.atomic.AtomicBoolean();
                    Runnable done=()->{
                        if(!finished.compareAndSet(false,true))return;
                        if(pending.decrementAndGet()==0&&!failed.get()
                                &&privateRouteCurrent(connection,network,mapping,epoch,g)) {
                            Map<String,String> snapshot;
                            synchronized(observed) {snapshot=new LinkedHashMap<>(observed);}
                            Map<String,String> renames=PrivateAccountReconnectPolicy.findRenames(
                                    queries,accounts,snapshot,mapping);
                            for(Map.Entry<String,String> rename:renames.entrySet())
                                verifyIdentityPrivateTarget(connection,network,mapping,epoch,g,
                                        rename.getKey(),rename.getValue(),owners.get(rename.getKey()),accounts.get(rename.getKey()));
                        }
                    };
                    String token=handler.begin(channel,done,(nick,account)->{
                        boolean relevant=false;
                        for(String query:queries)if(mapping.equals(query,nick)) {relevant=true;break;}
                        if(!relevant&&PrivateAccountReconnectPolicy.authenticated(account))
                            for(String expected:accounts.values())if(mapping.equals(expected,account)) {relevant=true;break;}
                        if(!relevant)return;
                        synchronized(observed) {
                            String existing=null;
                            for(String n:observed.keySet())if(mapping.equals(n,nick)) {existing=n;break;}
                            if(existing!=null) {
                                if(!mapping.equals(observed.get(existing),account))failed.set(true);
                            } else observed.put(nick,account);
                        }
                    });
                    connection.sendCommandRaw(WhoXAccountHandler.query(channel,token),null,error->{failed.set(true);done.run();});
                }
            } catch(RuntimeException e) {Log.w("ServerConnectionInfo","Private target reconciliation unavailable");}
        });
    }

    private void verifyIdentityPrivateTarget(IRCConnection connection,String network,IRCCaseMapping mapping,
            long epoch,long generation,String oldNick,String newNick,String owner,String account) {
        if(owner==null||account==null||!privateRouteCurrent(connection,network,mapping,epoch,generation)
                ||!hasOpenConversation(oldNick)||hasOpenConversation(newNick))return;
        connection.sendWhois(oldNick,info->{},error->{
            if(!(error instanceof NumericReplyException)
                    ||((NumericReplyException)error).getErrorCommandId()!=WhoisCommandHandler.ERR_NOSUCHNICK
                    ||!privateRouteCurrent(connection,network,mapping,epoch,generation))return;
            connection.sendWhois(newNick,info->{
                if(info==null||!privateRouteCurrent(connection,network,mapping,epoch,generation)
                        ||!mapping.equals(newNick,info.getNick())||!mapping.equals(account,info.getLoggedInAsAccount())
                        ||info.getUser()==null||info.getHost()==null)return;
                ServerConnectionData data=connection.getServerConnectionData();
                data.getIdentityCache().note(newNick,info.getUser(),info.getHost(),info.getLoggedInAsAccount());
                java.util.function.Supplier<PrivateHistoryScope> captured=mPrivateHistoryRouter.captureVerifiedPeer(newNick);
                if(captured==null)return;
                PRIVATE_ROUTE_WORKER.execute(()->{
                    PrivateHistoryScope resolved=captured.get();
                    io.mrarm.chatlib.irc.IrcIdentityCache.Identity live=data.getIdentityCache().get(newNick);
                    if(resolved!=null&&owner.equals(resolved.owner)&&privateRouteCurrent(connection,network,mapping,epoch,generation)
                            &&hasOpenConversation(oldNick)&&!hasOpenConversation(newNick)
                            &&data.getIdentityCache().get(oldNick)==null&&live!=null&&live.accountKnown
                            &&mapping.equals(account,live.account)&&info.getUser().equals(live.ident)
                            &&info.getHost().equalsIgnoreCase(live.host))
                        followIdentityPrivateNickChange(oldNick,newNick);
                });
            },failure->{});
        });
    }

    /** A server NICK only changes the live destination. The identity-scoped
     * store has no nickname table to rename, and the previous row IDs survive. */
    private void followIdentityPrivateNickChange(String oldNick,String newNick) {
        followIdentityPrivateNickChange(oldNick,newNick,true);
    }

    private void followIdentityPrivateNickChange(String oldNick,String newNick,boolean publish) {
        if(oldNick==null||newNick==null||oldNick.equalsIgnoreCase(newNick))return;
        if(mPrivateHistoryRouter!=null)mPrivateHistoryRouter.forget(oldNick);
        synchronized(this) {
            if(!PrivateConversationAliases.hasVisibleConversationForCurrentNick(mChannels,mQueryNickAliases,oldNick))return;
            PrivateConversationAliases.recordNickChange(mQueryNickAliases,oldNick,newNick);
        }
        if(mPrivateHistoryRouter!=null)mPrivateHistoryRouter.renameConversation(oldNick,newNick);
        mChatUIData.renameChannel(oldNick, newNick);
        mNotificationData.discardRenamedChannel(oldNick);
        // Update only the visible target; stored private rows retain their IDs.
        NotificationManager.getInstance().onPrivateConversationRenamed(this, oldNick, newNick);
        if(publish) {
            List<String> channels = getChannels();
            setChannels(channels == null ? Collections.emptyList() : channels);
        }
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

    public synchronized boolean hasChannel(String channel) {
        if(channel==null||mChannels==null)return false;
        for(String c:mChannels)if(channel.equalsIgnoreCase(c))return true;
        return false;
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
        ChatApi api=mApi;
        Runnable open=()->{
            // A deliberate open is a fresh opportunity to use identity evidence
            // that may have arrived after the previous reconciliation attempt.
            synchronized(this) {mPrivateOpenChecks.remove(target.toLowerCase(Locale.ROOT));}
            boolean pending=beginPrivateOpen(target);
            api.joinChannels(Collections.singletonList(target), ignored -> {
                boolean deferred=false;
                synchronized(this) {
                    PendingPrivateOpen opening=mPendingPrivateOpens.get(target.toLowerCase(Locale.ROOT));
                    if(opening!=null && onRegistered!=null) {
                        opening.callbacks.add(onRegistered);
                        deferred=true;
                    }
                }
                if(pending)resolvePrivateOpen(target);
                if(!deferred && onRegistered!=null)onRegistered.run();
            }, error->{
                if(pending) {
                    PendingPrivateOpen opening;
                    synchronized(this) {opening=mPendingPrivateOpens.get(target.toLowerCase(Locale.ROOT));}
                    if(opening!=null)finishPrivateOpen(opening,null);
                }
            });
        };
        if(isConnected()
                &&api instanceof ServerConnectionApi&&!isKnownServiceNick(target)) {
            ServerConnectionData data=((ServerConnectionApi)api).getServerConnectionData();
            synchronized(this) {
                String key=target.toLowerCase(Locale.ROOT);
                mQueryNickAliases.remove(key);
                mVerifiedPrivateAliasSessions.remove(key);
            }
            io.mrarm.chatlib.irc.IrcIdentityCache.Identity peer=data.getIdentityCache().get(target);
            if(peer==null||peer.ident==null||peer.host==null||!peer.accountKnown) {
                long epoch=mPrivateTransportEpoch;
                api.sendWhois(target,info->{
                    if(api!=getApiInstance()||epoch!=mPrivateTransportEpoch)return;
                    if(info!=null&&data.getSupportList().getCaseMapping().equals(target,info.getNick()))
                        data.getIdentityCache().note(target,info.getUser(),info.getHost(),
                                info.getLoggedInAsAccount()==null?"*":info.getLoggedInAsAccount());
                    open.run();
                },error->{if(api==getApiInstance()&&epoch==mPrivateTransportEpoch)open.run();});
                return;
            }
        }
        open.run();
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
        for (String target : PrivateConversationAliases.buildCloseTargets(aliases, channel)) {
            if(mPrivateHistoryRouter!=null)mPrivateHistoryRouter.closeConversation(target);
            getApiInstance().leaveChannel(target, reason, null, null);
        }
    }

    public void setChannels(List<String> channels) {
        // chatlib may emit a stale list immediately after NICK. Resolve aliases here so the
        // obsolete empty query cannot be recreated by that delayed callback.
        List<String> normalized = new ArrayList<>();
        synchronized (this) {
            for (String channel : channels) {
                PendingPrivateOpen pending=channel==null?null:
                        mPendingPrivateOpens.get(channel.toLowerCase(Locale.ROOT));
                if(pending!=null&&!pending.alreadyVisible)continue;
                PrivateConversationAliases.addVisible(normalized,mQueryNickAliases,channel);
            }
        }
        Collections.sort(normalized, String::compareToIgnoreCase);
        synchronized (this) {
            mChannels = normalized;
            Set<String> retained=new LinkedHashSet<>(mPendingPrivateOpens.keySet());
            for(String name:normalized)if(name!=null)retained.add(name.toLowerCase(Locale.ROOT));
            mPrivateOpenChecks.keySet().retainAll(retained);
        }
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

    private final Runnable mReconnectRunnable=()->runRetry();

    private synchronized void runRetry(){
        if(mRetryAt<0||mState!=ConnectionState.IDLE||mUserDisconnectRequest||!mNetworkAvailable)return;
        if(!mRetryFallback&&(!AppSettings.isReconnectEnabled()||
                (AppSettings.isReconnectWiFiOnly()&&!ServerConnectionManager.isWifiConnected(mManager.getContext()))))return;
        long remaining=mRetryAt-android.os.SystemClock.elapsedRealtime();
        if(remaining>0)mReconnectHandler.postDelayed(mReconnectRunnable,remaining);
        else connectAutomatically();
    }

    public interface InfoChangeListener {
        void onConnectionInfoChanged(ServerConnectionInfo connection);
    }

    public interface ChannelListChangeListener {
        void onChannelListChanged(ServerConnectionInfo connection, List<String> newChannels);
    }

}
