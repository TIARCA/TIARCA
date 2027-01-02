package io.mrarm.chatlib.irc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;

import io.mrarm.chatlib.ChannelListListener;
import io.mrarm.chatlib.NoSuchChannelException;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.cap.CapabilityManager;
import io.mrarm.chatlib.message.WritableMessageStorageApi;
import io.mrarm.chatlib.user.UserInfo;
import io.mrarm.chatlib.user.WritableUserInfoApi;

public class ServerConnectionData {

    private ServerConnectionApi api;
    private String userNick;
    private String userUser;
    private String userHost;
    private final HashMap<String, ChannelData> joinedChannels = new HashMap<>();
    private final IrcIdentityCache identityCache = new IrcIdentityCache();
    private volatile PassiveIdentityObserver passiveIdentityObserver;
    private volatile java.util.function.BiConsumer<String, String> privateNickChange;

    public void setPrivateNickChangeListener(java.util.function.BiConsumer<String, String> listener) {
        privateNickChange = listener;
    }

    void notifyPrivateNickChange(String oldNick, String newNick) {
        if (privateNickChange != null) privateNickChange.accept(oldNick, newNick);
    }

    // Local echo bypasses the remote PRIVMSG command wrapper. Let the app reserve
    // a private query before chatlib publishes it, then resolve after storage is queued.
    private volatile java.util.function.Function<String, Runnable> privateLocalEcho;

    public void setPrivateLocalEchoListener(java.util.function.Function<String, Runnable> listener) {
        privateLocalEcho = listener;
    }

    public Runnable beginPrivateLocalEcho(String nick) {
        java.util.function.Function<String, Runnable> listener = privateLocalEcho;
        if (listener == null || nick == null || nick.isEmpty()
                || supportList.getSupportedChannelTypes().contains(nick.charAt(0))
                || supportList.getStatusMessageChannel(nick) != null
                || supportList.getCaseMapping().equals(nick, userNick)) return null;
        return listener.apply(nick);
    }

    public void setPassiveIdentityObserver(PassiveIdentityObserver observer) {
        passiveIdentityObserver = observer;
    }

    public PassiveIdentityObserver getPassiveIdentityObserver() {
        return passiveIdentityObserver;
    }
    private final OutgoingMessageTracker outgoingMessages = new OutgoingMessageTracker(this);

    public OutgoingMessageTracker getOutgoingMessages() { return outgoingMessages; }
    private final WhoSnapshotCollector whoSnapshotCollector = new WhoSnapshotCollector();

    public WhoSnapshotCollector getWhoSnapshotCollector() {
        return whoSnapshotCollector;
    }

    public IrcIdentityCache getIdentityCache() {
        return identityCache;
    }
    private ServerStatusData serverStatusData = new ServerStatusData();
    private WritableUserInfoApi userInfoApi;
    private WritableMessageStorageApi messageStorageApi;
    private ChannelDataStorage channelDataStorage;
    private NickPrefixParser nickPrefixParser = OneCharNickPrefixParser.getInstance();
    private volatile ServerSupportList supportList = new ServerSupportList();
    private volatile java.util.function.Consumer<String> networkSupportListener;
    private final MessageFilterList messageFilterList = new MessageFilterList();
    private CommandHandlerList commandHandlerList = new CommandHandlerList();
    private CapabilityManager capabilityManager = new CapabilityManager(this);
    private final List<ChannelListListener> channelListListeners = new ArrayList<>();
    private final List<ServerNoticeListener> serverNoticeListeners = new ArrayList<>();
    private final java.util.concurrent.CopyOnWriteArrayList<IdentityObservationListener> identityObservationListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private long registrationTimeMillis;
    private BooleanSupplier separateStatusMessageTargetsSupplier = () -> false;

    public ServerConnectionData() {
        commandHandlerList.addDefaultHandlers();
        capabilityManager.addDefaultCapabilities();
    }

    public synchronized void setUserNick(String nick) {
        userNick = nick;
    }

    public synchronized String getUserNick() {
        return userNick;
    }

    public synchronized void markRegistered() {
        registrationTimeMillis = System.currentTimeMillis();
    }

    public synchronized long getRegistrationTimeMillis() {
        return registrationTimeMillis;
    }

    public synchronized void setUserExtraInfo(String user, String host) {
        userUser = user;
        userHost = host;
    }

    public synchronized String getUserUser() {
        return userUser;
    }

    public synchronized String getUserHost() {
        return userHost;
    }

    public ServerConnectionApi getApi() {
        return api;
    }

    public void setApi(ServerConnectionApi api) {
        this.api = api;
    }

    public synchronized WritableUserInfoApi getUserInfoApi() {
        return userInfoApi;
    }

    public synchronized void setUserInfoApi(WritableUserInfoApi api) {
        this.userInfoApi = api;
        api.setChannelLookup(this::channelsForUser);
    }

    private Set<String> channelsForUser(UUID id) {
        List<ChannelData> snapshot;
        synchronized (joinedChannels) {
            snapshot = new ArrayList<>(joinedChannels.values());
        }
        Set<String> channels = new HashSet<>();
        for (ChannelData channel : snapshot)
            if (channel.getMember(id) != null) channels.add(channel.getName());
        return channels;
    }

    public synchronized WritableMessageStorageApi getMessageStorageApi() {
        return messageStorageApi;
    }

    public synchronized void setMessageStorageApi(WritableMessageStorageApi messageStorageApi) {
        this.messageStorageApi = messageStorageApi;
    }

    public synchronized ChannelDataStorage getChannelDataStorage() {
        return channelDataStorage;
    }

    public synchronized void setChannelDataStorage(ChannelDataStorage channelDataStorage) {
        this.channelDataStorage = channelDataStorage;
    }

    public NickPrefixParser getNickPrefixParser() {
        return nickPrefixParser;
    }

    public void setNickPrefixParser(NickPrefixParser parser) {
        this.nickPrefixParser = parser;
    }

    public ServerSupportList getSupportList() {
        return supportList;
    }

    public void setNetworkSupportListener(java.util.function.Consumer<String> listener) {
        networkSupportListener = listener;
    }

    public void notifyNetworkSupportChanged(String value) {
        java.util.function.Consumer<String> listener = networkSupportListener;
        if (listener != null) listener.accept(value);
    }

    public synchronized void setSeparateStatusMessageTargetsSupplier(BooleanSupplier supplier) {
        separateStatusMessageTargetsSupplier = supplier == null ? () -> false : supplier;
    }

    public synchronized boolean shouldSeparateStatusMessageTargets() {
        return separateStatusMessageTargetsSupplier.getAsBoolean();
    }

    public io.mrarm.chatlib.irc.handlers.NamesReplyCommandHandler getNamesHandler() {
        return commandHandlerList.getHandler(io.mrarm.chatlib.irc.handlers.NamesReplyCommandHandler.class);
    }

    public CommandHandlerList getCommandHandlerList() {
        return commandHandlerList;
    }

    public CapabilityManager getCapabilityManager() {
        return capabilityManager;
    }

    public MessageFilterList getMessageFilterList() {
        return messageFilterList;
    }

    public ChannelData getJoinedChannelData(String channelName) throws NoSuchChannelException {
        String lChannelName = channelName.toLowerCase(Locale.ROOT);
        synchronized (joinedChannels) {
            if (!joinedChannels.containsKey(lChannelName))
                throw new NoSuchChannelException();
            return joinedChannels.get(lChannelName);
        }
    }

    public List<String> getJoinedChannelList() {
        synchronized (joinedChannels) {
            ArrayList<String> list = new ArrayList<>();
            for (ChannelData cdata : joinedChannels.values())
                list.add(cdata.getName());
            return list;
        }
    }

    public void onChannelJoined(String channelName) {
        String lChannelName = channelName.toLowerCase(Locale.ROOT);
        synchronized (joinedChannels) {
            if (joinedChannels.containsKey(lChannelName))
                return;
            ChannelData data = new ChannelData(this, channelName);
            data.loadFromStoredData();
            joinedChannels.put(lChannelName, data);
        }
        synchronized (channelListListeners) {
            if (channelListListeners.size() > 0) {
                List<String> joinedChannels = getJoinedChannelList();
                for (ChannelListListener listener : channelListListeners) {
                    listener.onChannelJoined(channelName);
                    listener.onChannelListChanged(joinedChannels);
                }
            }
        }
    }

    public void onChannelLeft(String channelName) {
        String lChannelName = channelName.toLowerCase(Locale.ROOT);
        ChannelData channelData;
        synchronized (joinedChannels) {
            channelData = joinedChannels.remove(lChannelName);
            if (channelData == null)
                return;
        }
        getNamesHandler().channelLeft(channelName);
        identityCache.channelLeft(channelName);
        synchronized (channelListListeners) {
            if (channelListListeners.size() > 0) {
                List<String> joinedChannels = getJoinedChannelList();
                for (ChannelListListener listener : channelListListeners) {
                    listener.onChannelLeft(channelName);
                    listener.onChannelListChanged(joinedChannels);
                }
            }
        }
    }

    void reset() {
        synchronized (joinedChannels) {
            joinedChannels.clear();
        }
        synchronized (this) {
            registrationTimeMillis = 0L;
        }
        supportList=new ServerSupportList();
        whoSnapshotCollector.cancel();
        synchronized(this){userUser=null;userHost=null;}
        identityCache.clear();
        getCapabilityManager().reset();
        try {
            getUserInfoApi().clearAllUsersAwayStates(null, null).get();
        } catch (InterruptedException | ExecutionException e) {
            throw new RuntimeException(e);
        }
    }

    /** Updates one user's away state and refreshes every channel list containing that user. */
    public void setUserAway(String nick, String user, String host, boolean away, String message) {
        try {
            UserInfo userInfo = getUserInfoApi().getUser(nick, user, host, null, null).get();
            getUserInfoApi().setUserAway(userInfo.getUUID(), away, message, null, null).get();
            for (String channel : new ArrayList<>(userInfo.getChannels())) {
                try {
                    getJoinedChannelData(channel).callMemberListChanged();
                } catch (NoSuchChannelException ignored) {
                }
            }
        } catch (InterruptedException | ExecutionException e) {
            throw new RuntimeException(e);
        }
    }

    public void addLocalMessageToAllChannels(MessageInfo messageInfo) {
        messageStorageApi.addMessage(null, messageInfo, null, null);
    }

    public ServerStatusData getServerStatusData() {
        return serverStatusData;
    }

    public void subscribeChannelList(ChannelListListener listener) {
        channelListListeners.add(listener);
    }

    public void unsubscribeChannelList(ChannelListListener listener) {
        channelListListeners.remove(listener);
    }

    public void addServerNoticeListener(ServerNoticeListener listener) {
        if (listener == null)
            return;
        synchronized (serverNoticeListeners) {
            if (!serverNoticeListeners.contains(listener))
                serverNoticeListeners.add(listener);
        }
    }

    public void removeServerNoticeListener(ServerNoticeListener listener) {
        synchronized (serverNoticeListeners) {
            serverNoticeListeners.remove(listener);
        }
    }

    public void notifyServerNotice(String text) {
        List<ServerNoticeListener> listeners;
        synchronized (serverNoticeListeners) {
            listeners = new ArrayList<>(serverNoticeListeners);
        }
        for (ServerNoticeListener listener : listeners)
            listener.onServerNotice(text);
    }

    public interface IdentityObservationListener {
        void onIdentityObservation(String event, String nick, IrcIdentityCache.Identity identity);
    }

    public void addIdentityObservationListener(IdentityObservationListener listener) {
        identityObservationListeners.addIfAbsent(listener);
    }

    public void removeIdentityObservationListener(IdentityObservationListener listener) {
        identityObservationListeners.remove(listener);
    }

    public void notifyIdentityObservation(String event, String nick) {
        if (identityObservationListeners.isEmpty()) return;
        IrcIdentityCache.Identity identity = identityCache.get(nick);
        if (identity == null) return;
        for (IdentityObservationListener listener : identityObservationListeners) {
            try { listener.onIdentityObservation(event, nick, identity); }
            catch (RuntimeException ignored) { /* Observers cannot disrupt IRC. */ }
        }
    }

    public interface ServerNoticeListener {
        void onServerNotice(String text);
    }
    
}
