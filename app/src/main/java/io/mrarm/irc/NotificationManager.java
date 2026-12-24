package io.mrarm.irc;

import android.annotation.SuppressLint;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannelGroup;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

import io.mrarm.chatlib.ChatApi;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.config.InAppAlertSettings;
import io.mrarm.irc.config.NotificationRule;
import io.mrarm.irc.config.NotificationRuleManager;
import io.mrarm.irc.config.NotificationCountStorage;
import io.mrarm.irc.util.WarningHelper;

public class NotificationManager {

    public static final int CHAT_SUMMARY_NOTIFICATION_ID = 101;

    private static final String NOTIFICATION_CHANNEL_GROUP_SYSTEM = "01_system";
    private static final String NOTIFICATION_CHANNEL_GROUP_DEFAULT_RULES = "02_default";
    private static final String NOTIFICATION_CHANNEL_GROUP_USER_RULES = "03_user";
    public static final String NOTIFICATION_GROUP_CHAT = "chat";

    static boolean canPostNotifications(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    static boolean postNotification(Context context, int id, Notification notification) {
        return postNotification(context, null, id, notification);
    }

    @SuppressLint("MissingPermission")
    static boolean postNotification(Context context, String tag, int id, Notification notification) {
        if (!canPostNotifications(context)) {
            return false;
        }
        try {
            NotificationManagerCompat.from(context).notify(tag, id, notification);
            return true;
        } catch (SecurityException ignored) {
            return false;
        }
    }

    private static final NotificationManager sInstance = new NotificationManager();

    public static NotificationManager getInstance() {
        return sInstance;
    }

    private final List<UnreadMessageCountCallback> mGlobalUnreadCallbacks = new ArrayList<>();
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private volatile InAppAlertListener mInAppAlertListener;
    private volatile Object mAlertListenerSession = new Object();
    // Access to the queue is confined to the main/UI thread.
    private final InAppAlertQueue mInAppAlerts = new InAppAlertQueue();

    /** Only a resumed MainActivity receives UI callbacks; the queue survives recreation. */
    public void setInAppAlertListener(InAppAlertListener listener) {
        mAlertListenerSession = new Object();
        mInAppAlertListener = listener;
        if (listener != null) {
            if (!InAppAlertSettings.isEnabled())
                mInAppAlerts.clear();
            else
                mInAppAlerts.removeDisabledTypes(
                        InAppAlertSettings.isPrivateMessagesEnabled(),
                        InAppAlertSettings.isMentionsEnabled());
            listener.onInAppAlertsChanged(false);
        }
    }

    public InAppAlertQueue.Alert getCurrentInAppAlert() {
        return mInAppAlerts.current();
    }

    public int getWaitingInAppAlertCount() {
        return mInAppAlerts.waitingCount();
    }

    /** Dismisses only the displayed alert and reveals the next waiting alert. */
    public void dismissCurrentInAppAlert() {
        if (mInAppAlerts.dismissCurrent() && mInAppAlertListener != null)
            mInAppAlertListener.onInAppAlertsChanged(false);
    }

    /** Opening a private conversation acknowledges its banners, but never channel mentions. */
    public void onPrivateConversationViewed(ServerConnectionInfo connection, String target) {
        if (connection == null || target == null || target.isEmpty())
            return;
        ChatApi api = connection.getApiInstance();
        if (!(api instanceof ServerConnectionApi))
            return;
        ServerConnectionData data = ((ServerConnectionApi) api).getServerConnectionData();
        if (data.getSupportList().getStatusMessageChannel(target) != null ||
                data.getSupportList().getSupportedChannelTypes().contains(target.charAt(0)))
            return;
        if (mInAppAlerts.dismissPrivateConversation(connection.getUUID(), target,
                data.getSupportList().getCaseMapping()) && mInAppAlertListener != null)
            mInAppAlertListener.onInAppAlertsChanged(false);
    }

    /** Keep queued foreground PVT alerts linked to the query after its history moves. */
    public void onPrivateConversationRenamed(ServerConnectionInfo connection,
                                              String oldNick, String newNick) {
        if (connection == null || oldNick == null || newNick == null)
            return;
        ChatApi api = connection.getApiInstance();
        if (!(api instanceof ServerConnectionApi))
            return;
        io.mrarm.chatlib.irc.IRCCaseMapping mapping = ((ServerConnectionApi) api)
                .getServerConnectionData().getSupportList().getCaseMapping();
        mUiHandler.post(() -> {
            if (mInAppAlerts.renamePrivateConversation(connection.getUUID(), oldNick,
                    newNick, mapping) && mInAppAlertListener != null)
                mInAppAlertListener.onInAppAlertsChanged(false);
        });
    }

    public interface InAppAlertListener {
        void onInAppAlertsChanged(boolean newlyReceived);

        /** Called on the UI thread before adding a foreground alert to the queue. */
        boolean isConversationVisible(ServerConnectionInfo connection, String target);
    }

    /** A 718 is a private-message request, independent of the selected conversation. */
    public void processCallerIdRequest(ServerConnectionInfo connection, String nick) {
        if (nick == null || nick.isEmpty())
            return;
        enqueueInAppAlert(connection, InAppAlertQueue.Alert.callerId(connection.getUUID(), nick));
    }

    /**
     * Retain alerts received while the activity is paused. Only the currently resumed
     * activity may suppress a message from its visible chat or play the arrival sound.
     * Capturing the listener also prevents a background arrival processed after resume
     * from being mistaken for a message that was already visible to the user.
     */
    void enqueueInAppAlert(ServerConnectionInfo connection, InAppAlertQueue.Alert alert) {
        Object sessionAtArrival = mAlertListenerSession;
        InAppAlertListener listenerAtArrival = mInAppAlertListener;
        mUiHandler.post(() -> {
            if (!InAppAlertSettings.isEnabled() ||
                    (alert.privateMessage ? !InAppAlertSettings.isPrivateMessagesEnabled()
                            : !InAppAlertSettings.isMentionsEnabled()))
                return;

            InAppAlertListener listener = mInAppAlertListener;
            boolean sameSession = listener != null && listener == listenerAtArrival
                    && sessionAtArrival == mAlertListenerSession;
            if (!alert.callerId && sameSession &&
                    listener.isConversationVisible(connection, alert.target))
                return;

            if (mInAppAlerts.add(alert) && listener != null)
                listener.onInAppAlertsChanged(sameSession);
        });
    }

    private final Object mSummaryLock = new Object();
    private boolean mSummaryQueued;
    private String mLastSummaryChannel;

    public void processMessage(Context context, ServerConnectionInfo connection, String channel,
                               MessageInfo info, MessageId messageId) {
        ChannelNotificationManager channelManager = connection.getNotificationManager().getChannelManager(channel, true);
        boolean unreadType = info.getType() == MessageInfo.MessageType.NORMAL ||
                info.getType() == MessageInfo.MessageType.ME ||
                info.getType() == MessageInfo.MessageType.NOTICE;

        boolean messageFromOtherUser = info.getMessage()!=null && info.getSender()!=null &&
                info.getOutgoingId()==null && !info.getSender().getNick().equalsIgnoreCase(connection.getUserNick());
        String normalizedChannel = messageFromOtherUser ? normalizeRuleChannel(connection, channel) : channel;
        RuleEvaluation evaluation = messageFromOtherUser
                ? evaluateRules(connection, normalizedChannel, info) : null;
        NotificationRule rule = evaluation == null ? null : evaluation.notificationRule();
        if (unreadType)
            channelManager.addUnreadMessage(messageId);

        if (!messageFromOtherUser)
            return;

        // In-app alerts do not depend on Android notification permission or a visible
        // activity. Ignore history replay to avoid a burst of old alerts after reconnecting.
        if (InAppAlertSettings.isEnabled()) {
            boolean playback = evaluation.matches(NotificationRuleManager.sZNCPlaybackRule);
            boolean direct = normalizedChannel == null;
            boolean mention = evaluation.isMention();
            if (InAppAlertSettings.shouldAlert(true, direct, mention, playback, info.getType(),
                    InAppAlertSettings.isPrivateMessagesEnabled(),
                    InAppAlertSettings.isMentionsEnabled())) {
                String sender = info.getSender().getNick();
                String target = direct ? sender : normalizedChannel;
                enqueueInAppAlert(connection, new InAppAlertQueue.Alert(
                        connection.getUUID(), target, sender, info.getMessage(), direct,
                        messageId == null ? null : messageId.toString(), mention));
            }
        }

        if (rule == null || rule.settings.noNotification)
            return;
        String summaryChannel = null;
        synchronized (channelManager) {
            if (channelManager.addNotificationMessage(info, messageId))
                summaryChannel = channelManager.showNotification(context, rule);
        }
        // Never acquire another channel or connection map under this channel lock.
        if (summaryChannel != null)
            updateSummaryNotification(context, summaryChannel);
    }

    public boolean shouldMessageUseMentionFormatting(ServerConnectionInfo connection,
                                                     String channel, MessageInfo info) {
        if (info.getMessage()==null || info.getSender()==null || info.getOutgoingId()!=null ||
                (info.getSender().hasLiveIdentityObservation() &&
                info.getSender().getNick().equalsIgnoreCase(connection.getUserNick())))
            return false;
        return evaluateRules(connection, normalizeRuleChannel(connection, channel), info).isMention();
    }

    private RuleEvaluation evaluateRules(ServerConnectionInfo connection, String normalizedChannel,
                                         MessageInfo message) {
        ConnectionManager data = connection.getNotificationManager();
        // Keep rule order and the existing lazy loading of user settings.
        return new RuleEvaluation(NotificationRuleManager.getDefaultTopRules(),
                () -> NotificationRuleManager.getUserRules(connection.getConnectionManager().getContext()),
                NotificationRuleManager.getDefaultBottomRules(), NotificationRuleManager.sNickMentionRule,
                rule -> rule.appliesTo(data, normalizedChannel, message));
    }

    /** Single-message scope only: never reuse a match across messages or connections. */
    static final class RuleEvaluation {
        private final List<NotificationRule> top;
        private final Supplier<List<NotificationRule>> user;
        private final List<NotificationRule> bottom;
        private final NotificationRule nick;
        private final Predicate<NotificationRule> matcher;
        private final Map<NotificationRule, Boolean> matches = new IdentityHashMap<>();
        private List<NotificationRule> userRules;

        RuleEvaluation(List<NotificationRule> top, Supplier<List<NotificationRule>> user,
                       List<NotificationRule> bottom, NotificationRule nick,
                       Predicate<NotificationRule> matcher) {
            this.top = top;
            this.user = user;
            this.bottom = bottom;
            this.nick = nick;
            this.matcher = matcher;
        }

        boolean matches(NotificationRule rule) {
            return matches.computeIfAbsent(rule, matcher::test);
        }

        private List<NotificationRule> userRules() {
            if (userRules == null)
                userRules = user.get();
            return userRules;
        }

        private NotificationRule firstEnabled(List<NotificationRule> rules) {
            for (NotificationRule rule : rules)
                if (rule.settings.enabled && matches(rule))
                    return rule;
            return null;
        }

        NotificationRule notificationRule() {
            NotificationRule rule = firstEnabled(top);
            if (rule == null)
                rule = firstEnabled(userRules());
            return rule == null ? firstEnabled(bottom) : rule;
        }

        boolean isMention() {
            NotificationRule rule = firstEnabled(top);
            if (rule != null)
                return rule.settings.mentionFormatting;
            // Direct nick mentions remain recognized even if the built-in
            // Android notification rule is disabled or a custom rule wins.
            if (matches(nick))
                return true;
            rule = firstEnabled(userRules());
            return rule != null && rule.settings.mentionFormatting;
        }
    }

    /** Dismissing Android notifications is not a disconnect or a read acknowledgement. */
    void dismissAllNotifications(Context context, ServerConnectionInfo connection) {
        for (ChannelNotificationManager channel : connection.getNotificationManager().snapshotChannels())
            channel.cancelNotification(context);
        updateSummaryNotification(context, null);
    }

    public void clearAllNotifications(Context context, ServerConnectionInfo connection) {
        ConnectionManager connectionData = connection.getNotificationManager();
        List<ChannelNotificationManager> removed;
        synchronized (connectionData.mChannels) {
            removed = new ArrayList<>(connectionData.mChannels.values());
            connectionData.mChannels.clear();
        }
        for (ChannelNotificationManager mgr : removed)
            mgr.retire(context);
        updateSummaryNotification(context, null);
    }

    private String normalizeRuleChannel(ServerConnectionInfo connection, String channel) {
        ChatApi api = connection.getApiInstance();
        if (!(api instanceof ServerConnectionApi) || channel == null || channel.isEmpty())
            return channel;
        ServerConnectionData data = ((ServerConnectionApi) api).getServerConnectionData();
        String statusChannel = data.getSupportList().getStatusMessageChannel(channel);
        if (statusChannel != null)
            return statusChannel;
        if (!data.getSupportList().getSupportedChannelTypes().contains(channel.charAt(0)))
            return null;
        return channel;
    }

    public void onNotificationDismissed(Context context, ServerConnectionInfo connection,
                                        String channel) {
        ChannelNotificationManager channelManager = connection.getNotificationManager()
                .getChannelManager(channel, false);
        if (channelManager != null) {
            channelManager.onNotificationDismissed();
            updateSummaryNotification(context, null);
        }
    }


    public void updateSummaryNotification(Context context, String channel) {
        Context app = context.getApplicationContext();
        synchronized (mSummaryLock) {
            if (channel != null) mLastSummaryChannel = channel;
            if (mSummaryQueued) return;
            mSummaryQueued = true;
        }
        // Coalesce bursts and serialize summary posts/cancels on the main queue.
        // The lock protects only the request, never a scan or an Android call.
        mUiHandler.post(() -> {
            String preferred;
            synchronized (mSummaryLock) {
                mSummaryQueued = false;
                preferred = mLastSummaryChannel;
            }
            renderSummaryNotification(app, preferred);
        });
    }

    private void renderSummaryNotification(Context context, String preferred) {
        ChannelNotificationManager first = null;
        ChannelNotificationManager.SummarySnapshot firstSnapshot = null;
        int notificationCount = 0;
        boolean preferredPresent = false;
        StringBuilder longBuilder = new StringBuilder();
        ServerConnectionManager manager = ServerConnectionManager.getInstance(null);
        List<ServerConnectionInfo> connections = manager == null
                ? java.util.Collections.emptyList() : manager.getConnections();
        for (ServerConnectionInfo info : connections) {
            for (ChannelNotificationManager channelManager : info.getNotificationManager().snapshotChannels()) {
                ChannelNotificationManager.SummarySnapshot snapshot = channelManager.summarySnapshot();
                if (snapshot == null) continue;
                if (first == null) {
                    first = channelManager;
                    firstSnapshot = snapshot;
                } else longBuilder.append(context.getString(R.string.text_comma));
                if (snapshot.channelId.equals(preferred)) preferredPresent = true;
                longBuilder.append(channelManager.getChannel());
                notificationCount++;
            }
        }
        if (first == null) {
            NotificationManagerCompat.from(context).cancel(CHAT_SUMMARY_NOTIFICATION_ID);
            return;
        }
        NotificationCompat.Builder notification = new NotificationCompat.Builder(context,
                preferredPresent ? preferred : firstSnapshot.channelId);
        PendingIntent dismissIntent = PendingIntent.getBroadcast(context,
                ChannelNotificationManager.CHAT_DISMISS_INTENT_ID_START + CHAT_SUMMARY_NOTIFICATION_ID,
                ChannelNotificationManager.NotificationActionReceiver.getDismissIntentForSummary(context),
                PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        notification
                .setAutoCancel(true)
                .setSmallIcon(R.drawable.ic_notification_tiarca)
                .setGroup(NOTIFICATION_GROUP_CHAT)
                .setGroupSummary(true)
                .setColor(ContextCompat.getColor(context, R.color.colorNotificationMention))
                .setDeleteIntent(dismissIntent)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN);
        if (notificationCount > 1) {
            PendingIntent intent = PendingIntent.getActivity(context, CHAT_SUMMARY_NOTIFICATION_ID,
                    MainActivity.getLaunchIntent(context, null, null),
                    PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            notification
                    .setContentTitle(context.getResources().getQuantityString(R.plurals.notify_multiple_messages, notificationCount, notificationCount))
                    .setContentText(longBuilder.toString())
                    .setContentIntent(intent);
        } else {
            PendingIntent intent = PendingIntent.getActivity(context, CHAT_SUMMARY_NOTIFICATION_ID,
                    MainActivity.getLaunchIntent(context, first.getConnection(), first.getChannel()),
                    PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            notification
                    .setContentTitle(first.getChannel())
                    .setContentText(firstSnapshot.message.getNotificationText(context))
                    .setContentIntent(intent);
        }
        postNotification(context, CHAT_SUMMARY_NOTIFICATION_ID, notification.build());
    }


    public void addGlobalUnreadMessageCountCallback(UnreadMessageCountCallback callback) {
        synchronized (mGlobalUnreadCallbacks) {
            mGlobalUnreadCallbacks.add(callback);
        }
    }

    public void removeGlobalUnreadMessageCountCallback(UnreadMessageCountCallback callback) {
        synchronized (mGlobalUnreadCallbacks) {
            mGlobalUnreadCallbacks.remove(callback);
        }
    }

    public void callUnreadMessageCountCallbacks(ServerConnectionInfo connection, String channel,
                                                int messageCount, int oldMessageCount) {
        List<UnreadMessageCountCallback> callbacks;
        synchronized (mGlobalUnreadCallbacks) {
            callbacks = new ArrayList<>(mGlobalUnreadCallbacks);
        }
        for (UnreadMessageCountCallback cb : callbacks)
            cb.onUnreadMessageCountChanged(connection, channel, messageCount, oldMessageCount);
        connection.getNotificationManager().callUnreadMessageCountCallbacks(channel, messageCount,
                oldMessageCount);
    }


    private static void createChannelGroup(Context ctx, String id, CharSequence name) {
        NotificationChannelGroup group = new NotificationChannelGroup(id, name);
        android.app.NotificationManager mgr = (android.app.NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        mgr.createNotificationChannelGroup(group);
    }

    private static boolean sChannelsCreated = false;

    private static synchronized void createChannelGroups(Context ctx) {
        if (sChannelsCreated)
            return;
        createChannelGroup(ctx, NOTIFICATION_CHANNEL_GROUP_SYSTEM,
                ctx.getString(R.string.notification_channel_group_system));
        createChannelGroup(ctx, NOTIFICATION_CHANNEL_GROUP_DEFAULT_RULES,
                ctx.getString(R.string.notification_channel_group_default));
        createChannelGroup(ctx, NOTIFICATION_CHANNEL_GROUP_USER_RULES,
                ctx.getString(R.string.notification_channel_group_user));
        sChannelsCreated = true;
    }

    public static String getSystemNotificationChannelGroup(Context ctx) {
        createChannelGroups(ctx);
        return NOTIFICATION_CHANNEL_GROUP_SYSTEM;
    }

    public static String getDefaultNotificationChannelGroup(Context ctx) {
        createChannelGroups(ctx);
        return NOTIFICATION_CHANNEL_GROUP_DEFAULT_RULES;
    }

    public static String getUserNotificationChannelGroup(Context ctx) {
        createChannelGroups(ctx);
        return NOTIFICATION_CHANNEL_GROUP_USER_RULES;
    }

    public static void createDefaultChannels(Context context) {
        IRCService.createNotificationChannel(context);
        WarningHelper.getNotificationChannel(context);
        for (NotificationRule rule : NotificationRuleManager.getDefaultTopRules())
            ChannelNotificationManager.createChannel(context, rule);
        for (NotificationRule rule : NotificationRuleManager.getDefaultBottomRules())
            ChannelNotificationManager.createChannel(context, rule);
    }

    public static class ConnectionManager {

        private final ServerConnectionInfo mConnection;
        private final Map<NotificationRule, NotificationRule.ResolvedPattern> mCompiledPatterns = new java.util.WeakHashMap<>();
        private final Map<String, ChannelNotificationManager> mChannels = new HashMap<>();
        private final List<UnreadMessageCountCallback> mUnreadCallbacks = new ArrayList<>();

        public ConnectionManager(ServerConnectionInfo connection) {
            mConnection = connection;
        }

        public ServerConnectionInfo getConnection() {
            return mConnection;
        }

        public Map<NotificationRule, NotificationRule.ResolvedPattern> getCompiledPatterns() {
            return mCompiledPatterns;
        }

        public ChannelNotificationManager getChannelManager(String channel, boolean create) {
            synchronized (mChannels) {
                ChannelNotificationManager ret = mChannels.get(channel);
                if (ret == null && create) {
                    ret = new ChannelNotificationManager(mConnection, channel);
                    mChannels.put(channel, ret);
                }
                return ret;
            }
        }

        List<ChannelNotificationManager> snapshotChannels() {
            synchronized (mChannels) { return new ArrayList<>(mChannels.values()); }
        }

        /** Removes unread state left under a nickname replaced by IRC NICK. */
        public void discardRenamedChannel(String oldChannel) {
            ChannelNotificationManager old;
            synchronized (mChannels) {
                old = mChannels.remove(oldChannel);
                if (old == null) {
                    for (String key : new ArrayList<>(mChannels.keySet())) {
                        // The server-status notification manager is stored under a null key.
                        if (key != null && key.equalsIgnoreCase(oldChannel)) {
                            old = mChannels.remove(key);
                            break;
                        }
                    }
                }
            }
            if (old != null) {
                synchronized (old) {
                    old.clearUnreadMessages();
                    old.retire(mConnection.getConnectionManager().getContext());
                }
            } else {
                NotificationCountStorage.getInstance(mConnection.getConnectionManager().getContext())
                        .requestResetChannelCounter(mConnection.getUUID(), oldChannel);
            }
        }

        public UUID getServerUUID() {
            return mConnection.getUUID();
        }

        public void addUnreadMessageCountCallback(UnreadMessageCountCallback callback) {
            synchronized (mUnreadCallbacks) {
                mUnreadCallbacks.add(callback);
            }
        }

        public void removeUnreadMessageCountCallback(UnreadMessageCountCallback callback) {
            synchronized (mUnreadCallbacks) {
                mUnreadCallbacks.remove(callback);
            }
        }

        private void callUnreadMessageCountCallbacks(String channel, int messageCount,
                                                     int oldMessageCount) {
            List<UnreadMessageCountCallback> callbacks;
            synchronized (mUnreadCallbacks) {
                callbacks = new ArrayList<>(mUnreadCallbacks);
            }
            for (UnreadMessageCountCallback cb : callbacks)
                cb.onUnreadMessageCountChanged(mConnection, channel, messageCount, oldMessageCount);
        }

    }

    public interface UnreadMessageCountCallback {

        void onUnreadMessageCountChanged(ServerConnectionInfo info, String channel,
                                         int messageCount, int oldMessageCount);

    }


}
