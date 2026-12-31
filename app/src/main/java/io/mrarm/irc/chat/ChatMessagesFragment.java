package io.mrarm.irc.chat;

import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.mrarm.chatlib.ChannelInfoListener;
import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.StatusMessageListener;
import io.mrarm.chatlib.dto.ChannelInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.MessageFilterOptions;
import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageList;
import io.mrarm.chatlib.dto.MessageListAfterIdentifier;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.dto.StatusMessageList;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.chatlib.message.MessageListener;
import io.mrarm.chatlib.message.MessageStorageApi;
import io.mrarm.irc.ChannelNotificationManager;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.NotificationManager;
import io.mrarm.irc.R;
import android.view.ActionMode;
import java.util.Objects;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.lua.MaskFinderStatusMessageInfo;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.MessageFormatSettings;
import io.mrarm.irc.config.UiSettingChangeCallback;
import io.mrarm.irc.util.ScrollPosLinearLayoutManager;
import io.mrarm.irc.config.SettingsHelper;


public class ChatMessagesFragment extends Fragment implements StatusMessageListener,
        MessageListener, ChannelInfoListener, NotificationManager.UnreadMessageCountCallback {

    private static final String TAG = "ChatMessagesFragment";

    private static final String ARG_SERVER_UUID = "server_uuid";
    private static final String ARG_DISPLAY_STATUS = "display_status";
    private static final String ARG_CHANNEL_NAME = "channel";

    private static final int LOAD_MORE_BEFORE_INDEX = 10;
    private static final int MAX_LIVE_STATUS_MESSAGES = 200;
    private static final long OFFSCREEN_RELEASE_DELAY_MS = 60_000L;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private static final MessageFilterOptions sFilterJoinParts;

    private volatile MemberSnapshot mMembers = new MemberSnapshot(Collections.emptyList());

    /** One published roster snapshot for both completion and incoming-message membership checks. */
    static final class MemberSnapshot {
        final List<NickWithPrefix> members;
        private final java.util.Set<String> nicks=new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        MemberSnapshot(List<NickWithPrefix> members){
            this.members=Collections.unmodifiableList(new ArrayList<>(members));
            for(NickWithPrefix member:this.members)
                if(member!=null&&member.getNick()!=null)nicks.add(member.getNick());
        }
        boolean contains(String nick){return nick!=null&&nicks.contains(nick);}
    }

    private ServerConnectionInfo mConnection;
    private String mChannelName;
    private String mPrivateHistoryViewToken;
    private String mChannelTopic;
    private MessageSenderInfo mChannelTopicSetBy;
    private Date mChannelTopicSetOn;
    private volatile RecyclerView mRecyclerView;
    private ChatSelectTouchListener mSelectTouchListener;
    private volatile boolean mDestroyed;
    private ScrollPosLinearLayoutManager mLayoutManager;
    private ChatMessagesAdapter mAdapter;
    private ServerStatusMessagesAdapter mStatusAdapter;
    private List<StatusMessageInfo> mStatusMessages;
    private boolean mNeedsUnsubscribeChannelInfo = false;
    private boolean mNeedsUnsubscribeMessages = false;
    private boolean mNeedsUnsubscribeStatusMessages = false;
    private MessageListAfterIdentifier mLoadOlderIdentifier;
    private MessageListAfterIdentifier mLoadNewerIdentifier;
    private boolean mIsLoadingMore;
    private volatile int mMessageWindowGeneration;
    private MessageFilterOptions mMessageFilterOptions;
    private boolean mRevealSearchPresence;
    private View mJumpToLatest;
    private MessageId mPendingHighlightMessage;
    private long mUnreadCheckedFirst = -1;
    private long mUnreadCheckedLast = -1;
    private MessageId mUnreadCheckFor;
    private volatile boolean mIsResumed;
    private volatile boolean mMessagesChangedWhilePaused;
    private boolean mMessagesReleased;
    private long mOffscreenPausedAt;
    private final Runnable mReleaseOffscreenMessages = () -> {
        if (mIsResumed)
            return;
        if (mAdapter != null) {
            mAdapter.releaseMessages();
            mMessagesReleased = true;
            final long pausedFor = mOffscreenPausedAt == 0 ? -1 :
                    android.os.SystemClock.elapsedRealtime() - mOffscreenPausedAt;
            io.mrarm.irc.util.DiagnosticLog.i("STARTUP", () -> "phase=chat_window_release channel=" +
                    io.mrarm.irc.util.DiagnosticLog.pseudonym("channel", mChannelName) +
                    " paused_ms=" + pausedFor);
        }
    };

    static {
        sFilterJoinParts = new MessageFilterOptions();
        sFilterJoinParts.excludeMessageTypes = new ArrayList<>();
        sFilterJoinParts.excludeMessageTypes.add(MessageInfo.MessageType.JOIN);
        sFilterJoinParts.excludeMessageTypes.add(MessageInfo.MessageType.PART);
        sFilterJoinParts.excludeMessageTypes.add(MessageInfo.MessageType.QUIT);
        sFilterJoinParts.excludeMessageTypes.add(MessageInfo.MessageType.PRIVATE_PRESENCE_OFFLINE);
    }

    public ChatMessagesFragment() {
    }

    public static ChatMessagesFragment newInstance(ServerConnectionInfo server,
                                                   String channelName) {
        ChatMessagesFragment fragment = new ChatMessagesFragment();
        Bundle args = new Bundle();
        args.putString(ARG_SERVER_UUID, server.getUUID().toString());
        if (channelName != null)
            args.putString(ARG_CHANNEL_NAME, channelName);
        fragment.setArguments(args);
        return fragment;
    }

    public static ChatMessagesFragment newStatusInstance(ServerConnectionInfo server) {
        ChatMessagesFragment fragment = new ChatMessagesFragment();
        Bundle args = new Bundle();
        args.putString(ARG_SERVER_UUID, server.getUUID().toString());
        args.putBoolean(ARG_DISPLAY_STATUS, true);
        fragment.setArguments(args);
        return fragment;
    }

    private MessageFilterOptions getFilterOptions() {
        return mMessageFilterOptions;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Bundle args = getArguments();
        ServerConnectionInfo connectionInfo = ServerConnectionManager.getInstance(requireContext())
                .getConnectionForSavedState(args == null ? null : args.getString(ARG_SERVER_UUID));
        mConnection = connectionInfo;
        mChannelName = args == null ? null : args.getString(ARG_CHANNEL_NAME);
        if (connectionInfo == null) {
            // Nested fragments can be restored before their parent has a view.
            // Leave the orphan inert until MainActivity replaces the parent chat.
            Log.w(TAG, "Skipping restoration of a chat page without a server connection");
            return;
        }

        if (mChannelName != null) {
            mAdapter = new ChatMessagesAdapter(this, new ArrayList<>(), new ArrayList<>());
            mAdapter.setMessageFont(ChatSettings.getFont(), ChatSettings.getFontSize());

            connectionInfo.getApiInstance().getChannelInfo(mChannelName,
                    (ChannelInfo channelInfo) -> {
                        mChannelTopic = channelInfo.getTopic();
                        mChannelTopicSetBy = channelInfo.getTopicSetBy();
                        mChannelTopicSetOn = channelInfo.getTopicSetOn();
                        onMemberListChanged(channelInfo.getMembers());
                    }, null);

            connectionInfo.getApiInstance().subscribeChannelInfo(mChannelName, this, null, null);
            mNeedsUnsubscribeChannelInfo = true;

            ChatFragment.OneTimeMessageJump jump =
                    ((ChatFragment) getParentFragment()).getAndClearMessageJump(mChannelName);
            MessageId msgId = null;
            if (jump != null) {
                msgId = mConnection.getApiInstance().getMessageStorageApi()
                        .getMessageIdParser().parse(jump.mMessageId);
                mPendingHighlightMessage = msgId;
                mRevealSearchPresence = jump.mRevealPresence && hidesPresence();
            }
            reloadMessages(msgId);
        } else if (getArguments().getBoolean(ARG_DISPLAY_STATUS)) {
            mStatusAdapter = new ServerStatusMessagesAdapter(mConnection, new StatusMessageList(new ArrayList<>()));
            mStatusAdapter.setMessageFont(ChatSettings.getFont(), ChatSettings.getFontSize());

            connectionInfo.getApiInstance().subscribeStatusMessages(this,null,null);
            mNeedsUnsubscribeStatusMessages=true;
            reloadStatusMessages();
        }

        SettingsHelper.registerCallbacks(this);
    }

    @Override
    public void onDestroy() {
        mDestroyed = true;
        ++mMessageWindowGeneration;
        mMainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();

        if (mConnection == null)
            return;
        SettingsHelper.unregisterCallbacks(this);

        if (mNeedsUnsubscribeChannelInfo)
            mConnection.getApiInstance().unsubscribeChannelInfo(getArguments().getString(ARG_CHANNEL_NAME), ChatMessagesFragment.this, null, null);
        if (mNeedsUnsubscribeMessages)
            mConnection.getApiInstance().getMessageStorageApi().unsubscribeChannelMessages(getArguments().getString(ARG_CHANNEL_NAME), ChatMessagesFragment.this, null, null);
        if (mNeedsUnsubscribeStatusMessages)
            mConnection.getApiInstance().unsubscribeStatusMessages(ChatMessagesFragment.this, null, null);

        mConnection.getNotificationManager().removeUnreadMessageCountCallback(this);

    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        // ViewPager2 expects a view even if a stale page briefly survives restoration.
        if (mConnection == null)
            return new FrameLayout(requireContext());

        View rootView = inflater.inflate(R.layout.chat_messages_fragment, container, false);
        synchronized (this) {
            mRecyclerView = rootView.findViewById(R.id.messages);
            mJumpToLatest = rootView.findViewById(R.id.jump_to_latest);
        }
        mLayoutManager = new ScrollPosLinearLayoutManager(getContext());
        mLayoutManager.setStackFromEnd(true);
        mRecyclerView.setLayoutManager(mLayoutManager);
        mRecyclerView.setItemAnimator(null);

        mRecyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                if (mAdapter == null)
                    return;
                checkForUnreadMessages();
                updateReadPosition();
                int firstVisible = mLayoutManager.findFirstVisibleItemPosition();
                if (firstVisible >= 0 && firstVisible < LOAD_MORE_BEFORE_INDEX &&
                        !mIsLoadingMore && mLoadOlderIdentifier!=null && mAdapter.hasMessages()) {
                    mIsLoadingMore = true;
                    final int generation = mMessageWindowGeneration;
                    mConnection.getApiInstance().getMessageStorageApi().getMessages(mChannelName,
                            100, getFilterOptions(), mLoadOlderIdentifier,
                            (MessageList messages) -> {
                                updateMessageList(() -> {
                                    if (generation != mMessageWindowGeneration)
                                        return;
                                    if(!acceptPage(messages))return;
                                    boolean trimStart=mLayoutManager!=null&&
                                            mLayoutManager.findFirstVisibleItemPosition()>mAdapter.getItemCount()/2;
                                    mAdapter.addMessagesToTop(messages.getMessages(),
                                            messages.getMessageIds());
                                    mLoadOlderIdentifier = messages.getOlder();
                                    trimMessageWindow(trimStart);
                                    mIsLoadingMore = false;
                                    updateReadPosition();
                                });
                            }, error->paginationFailed(generation));
                }
                int lastVisible = mLayoutManager.findLastVisibleItemPosition();
                if (lastVisible <= mAdapter.getItemCount() &&
                        lastVisible > mAdapter.getItemCount() - LOAD_MORE_BEFORE_INDEX) {
                    if (mIsLoadingMore || mLoadNewerIdentifier == null || !mAdapter.hasMessages())
                        return;
                    mIsLoadingMore = true;
                    final int generation = mMessageWindowGeneration;
                    mConnection.getApiInstance().getMessageStorageApi().getMessages(mChannelName,
                            100, getFilterOptions(), mLoadNewerIdentifier,
                            (MessageList messages) -> {
                                updateMessageList(() -> {
                                    if (generation != mMessageWindowGeneration)
                                        return;
                                    if(!acceptPage(messages))return;
                                    boolean trimStart=mLayoutManager==null||
                                            mLayoutManager.findFirstVisibleItemPosition()>=mAdapter.getItemCount()/2;
                                    mAdapter.addMessagesToBottom(messages.getMessages(),
                                            messages.getMessageIds());
                                    mLoadNewerIdentifier = messages.getNewer();
                                    trimMessageWindow(trimStart);
                                    mIsLoadingMore = false;
                                    updateReadPosition();
                                });
                            }, error->paginationFailed(generation));
                }
            }
        });

        mJumpToLatest.setOnClickListener(v -> goToLatest());

        if (mAdapter != null) {
            mRecyclerView.setAdapter(mAdapter);

            ChatSelectTouchListener selectTouchListener = new ChatSelectTouchListener(mRecyclerView);
            mSelectTouchListener = selectTouchListener;
            selectTouchListener.setActionModeStateCallback((ActionMode actionMode,
                                                            boolean visible) -> {
                if (actionMode.getType() == ActionMode.TYPE_FLOATING)
                    return;
                ((ChatFragment) getParentFragment()).setTabsHidden(visible);
            });
            selectTouchListener.setDeleteSelectionListener(this::confirmDeleteSelectedMessages);
            selectTouchListener.setReplySelectionListener(this::canReplyAt, this::replyAt);
            mAdapter.setSelectListener(selectTouchListener);
            mRecyclerView.addOnItemTouchListener(selectTouchListener);
        } else if (mStatusAdapter != null) {
            mRecyclerView.setAdapter(mStatusAdapter);
        }

        if (mIsResumed && getParentFragment() instanceof ChatFragment)
            ((ChatFragment) getParentFragment()).scheduleComposerSync();

        updateUnreadCounter();

        // A near-message load can finish before this RecyclerView is created.
        // Finish any pending highlight once the view can actually scroll and flash.
        RecyclerView recycler=mRecyclerView;
        recycler.post(() -> {
            if(mRecyclerView==recycler&&mPendingHighlightMessage!=null&&mAdapter!=null)
                jumpToMessage(mPendingHighlightMessage, true);
        });

        return rootView;
    }

    public void markAsRead() {
        if (mConnection == null || mChannelName == null)
            return;
        ChannelNotificationManager mgr = mConnection.getNotificationManager()
                .getChannelManager(mChannelName, true);
        mgr.clearUnreadMessages();
        if (mAdapter != null)
            mAdapter.setNewMessagesStart(null);
        updateUnreadCounter();
    }

    private void goToLatest() {
        if (mLoadNewerIdentifier != null || mRevealSearchPresence)
            reloadMessages(null);
        else if (mRecyclerView != null && mAdapter != null && mAdapter.getItemCount() > 0)
            mRecyclerView.scrollToPosition(mAdapter.getItemCount() - 1);
    }

    public void jumpToMessage(String messageId) {
        jumpToMessage(messageId, false);
    }

    public void jumpToMessage(String messageId, boolean revealPresence) {
        if (messageId == null || mConnection == null)
            return;
        try {
            MessageId id = mConnection.getMessageIdParser().parse(messageId);
            if (revealPresence && hidesPresence() && !mRevealSearchPresence) {
                mRevealSearchPresence = true;
                mPendingHighlightMessage = id;
                reloadMessages(id);
            } else {
                jumpToMessage(id, true);
            }
        } catch (RuntimeException ignored) { }
    }

    boolean canReplyTo(MessageInfo message) {
        if (!ReplyTarget.isEligible(message) || mConnection == null || mChannelName == null
                || !mConnection.isConnected() || !(mConnection.getApiInstance() instanceof IRCConnection)
                || !(getParentFragment() instanceof ChatFragment))
            return false;
        ChatFragment parent = (ChatFragment) getParentFragment();
        return mChannelName.equals(parent.getCurrentChannel()) && parent.getSendMessageHelper() != null
                && ((IRCConnection) mConnection.getApiInstance()).getServerConnectionData()
                        .getCapabilityManager().isEnabled("message-tags");
    }

    boolean beginReply(MessageInfo message) {
        if (!canReplyTo(message))
            return false;
        return ((ChatFragment) getParentFragment()).getSendMessageHelper()
                .beginReply(mChannelName, message);
    }

    private boolean canReplyAt(int position) {
        if (mAdapter == null || position < 0 || position >= mAdapter.getItemCount())
            return false;
        ChatMessagesAdapter.Item entry = mAdapter.getMessage(position);
        return entry instanceof ChatMessagesAdapter.MessageItem
                && !((ChatMessagesAdapter.MessageItem) entry).mHidden
                && canReplyTo(((ChatMessagesAdapter.MessageItem) entry).mMessage);
    }

    private void replyAt(int position) {
        if (canReplyAt(position))
            beginReply(((ChatMessagesAdapter.MessageItem) mAdapter.getMessage(position)).mMessage);
    }

    void jumpToReplyOriginal(MessageId id) {
        jumpToMessage(id, true);
    }

    private void jumpToMessage(MessageId id, boolean highlight) {
        if (id == null || mAdapter == null || mRecyclerView == null)
            return;
        int index = mAdapter.findMessageWithId(id);
        if (index == -1) {
            mPendingHighlightMessage = highlight ? id : null;
            reloadMessages(id);
            return;
        }
        centerMessage(index, id, highlight);
    }

    private void centerMessage(int index, MessageId id, boolean highlight) {
        if (mRecyclerView == null || mLayoutManager == null)
            return;
        int available = Math.max(0, mRecyclerView.getHeight() - mRecyclerView.getPaddingTop() -
                mRecyclerView.getPaddingBottom());
        mLayoutManager.scrollToPositionWithOffset(index,
                mRecyclerView.getPaddingTop() + available / 2);
        RecyclerView recycler=mRecyclerView;
        recycler.post(() -> {
            if (mRecyclerView != recycler || mAdapter == null || mLayoutManager == null)
                return;
            int current = mAdapter.findMessageWithId(id);
            if (current == -1)
                return;
            View child = mLayoutManager.findViewByPosition(current);
            if (child != null) {
                int viewport = Math.max(0, mRecyclerView.getHeight() -
                        mRecyclerView.getPaddingTop() - mRecyclerView.getPaddingBottom());
                int offset = mRecyclerView.getPaddingTop() +
                        Math.max(0, (viewport - child.getHeight()) / 2);
                mLayoutManager.scrollToPositionWithOffset(current, offset);
            }
            if (highlight)
                mAdapter.flashMessage(mRecyclerView, current);
            updateReadPosition();
        });
    }

    @Override
    public void onDestroyView() {
        cancelLivePosition();
        if (mSelectTouchListener != null) {
            mSelectTouchListener.dispose();
            mSelectTouchListener = null;
        }
        if (mAdapter != null) {
            mAdapter.setSelectListener(null);
            mAdapter.clearReplyLookup();
        }
        if (mRecyclerView != null) {
            mRecyclerView.clearOnScrollListeners();
            mRecyclerView.setAdapter(null);
            mRecyclerView.setLayoutManager(null);
        }
        if (mJumpToLatest != null) mJumpToLatest.setOnClickListener(null);
        synchronized (this) {
            mRecyclerView = null;
            mJumpToLatest = null;
            mLayoutManager = null;
        }
        super.onDestroyView();
    }

    private boolean isPrivateConversation() {
        if (mChannelName == null || mChannelName.isEmpty() || mConnection == null)
            return false;
        if (!(mConnection.getApiInstance() instanceof ServerConnectionApi))
            return false;
        io.mrarm.chatlib.irc.ServerConnectionData data =
                ((ServerConnectionApi) mConnection.getApiInstance())
                        .getServerConnectionData();
        return !data.getSupportList().getSupportedChannelTypes().contains(mChannelName.charAt(0));
    }

    private boolean hidesPresence() {
        return isPrivateConversation() ? !ChatSettings.shouldShowPrivatePresenceEvents()
                : mConnection.shouldHideJoinPartMessages();
    }

    private void paginationFailed(int generation) {
        updateMessageList(()->{
            if(generation!=mMessageWindowGeneration)return;
            mIsLoadingMore=false;
            if(isPrivateConversation()&&mAdapter!=null)reloadMessages(null);
        });
    }

    private boolean acceptPage(MessageList messages) {
        if(mAdapter==null||mRecyclerView==null) {mIsLoadingMore=false;return false;}
        if(isPrivateConversation())for(MessageId id:messages.getMessageIds())
            if(!Objects.equals(mPrivateHistoryViewToken,
                    SQLiteMessageStorageApi.privateHistoryViewToken(id))) {
                reloadMessages(null);return false;
            }
        return true;
    }

    private void trimMessageWindow(boolean fromStart) {
        if(mAdapter.getItemCount()<=ChatMessagesAdapter.WINDOW_ITEMS)return;
        // Do not discard a physical boundary that cannot be paged back.
        if(!(mConnection.getApiInstance().getMessageStorageApi() instanceof
                SQLiteMessageStorageApi))return;
        if(mSelectTouchListener!=null&&mSelectTouchListener.hasActiveSelection())mSelectTouchListener.clearSelection();
        if(!mAdapter.trimWindow(fromStart))return;
        MessageListAfterIdentifier cursor=SQLiteMessageStorageApi
                .historyCursor(mAdapter.boundaryMessage(fromStart),!fromStart);
        if(fromStart)mLoadOlderIdentifier=cursor;
        else mLoadNewerIdentifier=cursor;
        mUnreadCheckedFirst=-1;mUnreadCheckedLast=-1;
    }

    private void reloadMessages(MessageId nearMessage) {
        // Search can temporarily reveal a stored presence event without changing settings.
        // Returning to the latest messages restores the normal visibility preference.
        if (nearMessage == null)
            mRevealSearchPresence = false;
        if (hidesPresence() && !mRevealSearchPresence)
            mMessageFilterOptions = sFilterJoinParts;
        else
            mMessageFilterOptions = null;
        final int generation = ++mMessageWindowGeneration;
        final long historyReadStarted = android.os.SystemClock.elapsedRealtime();
        final String diagnosticChannel = io.mrarm.irc.util.DiagnosticLog.pseudonym(
                "channel", mChannelName);
        // A full window reload supersedes any older/newer pagination still in flight.
        mLoadOlderIdentifier = null;
        mLoadNewerIdentifier = null;
        mIsLoadingMore = false;
        mUnreadCheckedFirst = -1;
        mUnreadCheckedLast = -1;
        mAdapter.setNewMessagesStart(mConnection.getNotificationManager()
                .getChannelManager(mChannelName, true).getFirstUnreadMessage());
        ResponseCallback<MessageList> cb = (MessageList messages) -> {
            final long storageCallbackAt = android.os.SystemClock.elapsedRealtime();
            if (generation != mMessageWindowGeneration)
                return;
            updateMessageList(() -> {
                if (generation != mMessageWindowGeneration)
                    return;
                final long uiApplyStarted = android.os.SystemClock.elapsedRealtime();
                java.util.List<MessageId> ids=messages.getMessageIds();
                mPrivateHistoryViewToken=ids.isEmpty()?null:
                        SQLiteMessageStorageApi.privateHistoryViewToken(ids.get(ids.size()-1));
                if(mSelectTouchListener!=null&&mSelectTouchListener.hasActiveSelection())mSelectTouchListener.clearSelection();
                mAdapter.setMessages(messages.getMessages(), ids);
                final long adapterAppliedAt = android.os.SystemClock.elapsedRealtime();
                final long storageWait = storageCallbackAt - historyReadStarted;
                final long mainQueueWait = uiApplyStarted - storageCallbackAt;
                final long adapterApplyMs = adapterAppliedAt - uiApplyStarted;
                final boolean hasRecycler = mRecyclerView != null;
                if (!hasRecycler || storageWait >= 1000 || mainQueueWait >= 500 ||
                        adapterApplyMs >= 500) {
                    io.mrarm.irc.util.DiagnosticLog.w("STARTUP", () ->
                            "phase=chat_history_applied channel=" + diagnosticChannel +
                                    " generation=" + generation + " messages=" + ids.size() +
                                    " storage_wait_ms=" + storageWait +
                                    " main_queue_wait_ms=" + mainQueueWait +
                                    " adapter_apply_ms=" + adapterApplyMs +
                                    " view_present=" + hasRecycler + " resumed=" + mIsResumed, null);
                }
                if (mRecyclerView != null) {
                    int nearIndex = nearMessage == null ? -1 : mAdapter.findMessageWithId(nearMessage);
                    if (nearIndex >= 0) {
                        boolean highlight = mPendingHighlightMessage != null &&
                                mPendingHighlightMessage.equals(nearMessage);
                        centerMessage(nearIndex, nearMessage, highlight);
                        if (highlight)
                            mPendingHighlightMessage = null;
                    } else {
                        mRecyclerView.scrollToPosition(mAdapter.getItemCount() - 1);
                        if (nearMessage != null && mPendingHighlightMessage != null) {
                            Toast.makeText(getContext(), R.string.mention_unavailable,
                                    Toast.LENGTH_SHORT).show();
                            mPendingHighlightMessage = null;
                        }
                    }
                    mRecyclerView.post(this::updateReadPosition);
                    RecyclerView renderedRecycler = mRecyclerView;
                    renderedRecycler.postOnAnimation(() -> {
                        final long renderedAt = android.os.SystemClock.elapsedRealtime();
                        final long firstFrameWait = renderedAt - adapterAppliedAt;
                        if (firstFrameWait >= 1000) {
                            io.mrarm.irc.util.DiagnosticLog.w("STARTUP", () ->
                                    "phase=chat_history_render channel=" + diagnosticChannel +
                                    " generation=" + generation + " messages=" + ids.size() +
                                    " storage_wait_ms=" + storageWait +
                                    " main_queue_wait_ms=" + mainQueueWait +
                                    " adapter_apply_ms=" + adapterApplyMs +
                                    " first_frame_wait_ms=" + firstFrameWait +
                                    " resumed=" + mIsResumed +
                                    " view_attached=" + renderedRecycler.isAttachedToWindow(), null);
                        }
                    });
                }
                mLoadOlderIdentifier = messages.getOlder();
                mLoadNewerIdentifier = nearMessage == null ? null : messages.getNewer();
                mIsLoadingMore = false;
             });
        };
        MessageStorageApi storage = mConnection.getApiInstance().getMessageStorageApi();
        if(!mNeedsUnsubscribeMessages) {
            storage.subscribeChannelMessages(mChannelName,this,null,null);
            mNeedsUnsubscribeMessages=true;
        }
        io.mrarm.chatlib.ResponseErrorCallback failed=e->{
            io.mrarm.irc.util.DiagnosticLog.w("HISTORY",()->"Message window read failed",e);
            if(generation==mMessageWindowGeneration)mMessagesChangedWhilePaused=true;
        };
        if(nearMessage!=null)storage.getMessagesNear(mChannelName,nearMessage,getFilterOptions(),cb,failed);
        else storage.getMessages(mChannelName,100,getFilterOptions(),null,cb,failed);
    }

    // Maintain the unread boundary and automatic read state without an in-chat banner.
    private void updateUnreadCounter() {
        if (mConnection == null || mRecyclerView == null || mAdapter == null)
            return;
        ChannelNotificationManager mgr = mConnection.getNotificationManager()
                .getChannelManager(mChannelName, true);
        int unread = mgr.getUnreadMessageCount();
        MessageId firstUnread = mgr.getFirstUnreadMessage();
        if (unread > 0 && firstUnread == null) {
            mgr.clearUnreadMessages();
            unread = 0;
        }
        if (unread > 0) {
            int index = mAdapter.findMessageWithId(firstUnread);
            View view = index < 0 ? null :
                    mRecyclerView.getLayoutManager().findViewByPosition(index);
            if (view != null &&
                    mRecyclerView.getLayoutManager().isViewPartiallyVisible(view, true, true)) {
                mgr.clearUnreadMessages();
                unread = 0;
            }
        }
        if (unread > 0) {
            mAdapter.setNewMessagesStart(firstUnread);
            if (!firstUnread.equals(mUnreadCheckFor)) {
                mUnreadCheckFor = firstUnread;
                mUnreadCheckedFirst = -1;
                mUnreadCheckedLast = -1;
            }
        } else {
            mAdapter.setNewMessagesStart(null);
            mUnreadCheckFor = null;
            mUnreadCheckedFirst = -1;
            mUnreadCheckedLast = -1;
        }
    }

    public String getFirstVisibleMessageId() {
        if (mLayoutManager == null || mAdapter == null)
            return null;
        int position = mLayoutManager.findFirstVisibleItemPosition();
        ChatMessagesAdapter.Item item = position < 0 ? null : mAdapter.getMessage(position);
        return item instanceof ChatMessagesAdapter.MessageItem ?
                ((ChatMessagesAdapter.MessageItem) item).mMessageId.toString() : null;
    }

    // Live appends share one viewport/read update per frame. Never apply an old
    // scroll request to a newly loaded private-history window.
    private boolean mLivePositionQueued,mLiveFollow;
    private int mLivePositionGeneration;
    private final Runnable mLivePositionUpdate=()->{
        boolean follow=mLiveFollow;
        mLivePositionQueued=mLiveFollow=false;
        if(!mIsResumed||mRecyclerView==null||mAdapter==null
                ||mLivePositionGeneration!=mMessageWindowGeneration)return;
        if(follow&&mLoadNewerIdentifier==null&&mAdapter.getItemCount()>0)
            mRecyclerView.scrollToPosition(mAdapter.getItemCount()-1);
        updateReadPosition();
    };
    private void cancelLivePosition(){
        if (mRecyclerView != null) mRecyclerView.removeCallbacks(mLivePositionUpdate);
        mLivePositionQueued=mLiveFollow=false;
    }
    private void scheduleLivePosition(boolean follow){
        if(mLivePositionGeneration!=mMessageWindowGeneration)cancelLivePosition();
        mLivePositionGeneration=mMessageWindowGeneration;
        mLiveFollow|=follow;
        if (!mLivePositionQueued && mRecyclerView != null) {
            mLivePositionQueued = true;
            mRecyclerView.postOnAnimation(mLivePositionUpdate);
        }
    }

    private void updateReadPosition() {
        if (mConnection == null || mChannelName == null || mRecyclerView == null ||
                mAdapter == null || mLayoutManager == null)
            return;
        int last = mLayoutManager.findLastCompletelyVisibleItemPosition();
        boolean atBottom = mLoadNewerIdentifier == null && mAdapter.getItemCount() > 0 &&
                last >= mAdapter.getItemCount() - 2;
        if (mJumpToLatest != null)
            mJumpToLatest.setVisibility(mAdapter.getItemCount() > 0 &&
                    (!atBottom || mRevealSearchPresence) ?
                    View.VISIBLE : View.GONE);
        ChannelNotificationManager manager = mConnection.getNotificationManager()
                .getChannelManager(mChannelName, true);
        boolean visible = mIsResumed;
        manager.setAtBottom(visible && atBottom);
        if (visible && atBottom && manager.getUnreadMessageCount() > 0) {
            manager.clearUnreadMessages();
            mAdapter.setNewMessagesStart(null);
            updateUnreadCounter();
        }
    }

    private void checkForUnreadMessages() {
        if (mUnreadCheckFor == null || mConnection == null || mAdapter == null)
            return;
        LinearLayoutManager llm = (LinearLayoutManager) mRecyclerView.getLayoutManager();
        int firstPos = llm.findFirstCompletelyVisibleItemPosition();
        int lastPos = llm.findLastCompletelyVisibleItemPosition();
        long firstId = firstPos != RecyclerView.NO_POSITION ? mAdapter.getItemId(firstPos) : -1;
        long lastId = lastPos != RecyclerView.NO_POSITION ? mAdapter.getItemId(lastPos) : -1;
        boolean found = false;
        if (mUnreadCheckedFirst == -1 && firstId != -1) {
            mUnreadCheckedFirst = firstId;
            mUnreadCheckedLast = firstId;
            found = checkItemForUnread(
                    mAdapter.getMessage(mAdapter.getItemPosition(firstId)), mUnreadCheckFor);
        }
        while (firstId != -1 && firstId < mUnreadCheckedFirst) {
            found |= checkItemForUnread(mAdapter.getMessage(
                    mAdapter.getItemPosition(mUnreadCheckedFirst)), mUnreadCheckFor);
            if (found)
                break;
            --mUnreadCheckedFirst;
        }
        while (lastId != -1 && lastId > mUnreadCheckedLast) {
            found |= checkItemForUnread(mAdapter.getMessage(
                    mAdapter.getItemPosition(mUnreadCheckedLast)), mUnreadCheckFor);
            if (found)
                break;
            ++mUnreadCheckedLast;
        }
        if (found) {
            ChannelNotificationManager mgr = mConnection.getNotificationManager()
                    .getChannelManager(mChannelName, true);
            mgr.clearUnreadMessages();
            updateUnreadCounter();
            mUnreadCheckedFirst = -1;
            mUnreadCheckedLast = -1;
        }
    }

    private boolean checkItemForUnread(ChatMessagesAdapter.Item item, MessageId lookingFor) {
        if (item instanceof ChatMessagesAdapter.MessageItem) {
            return ((ChatMessagesAdapter.MessageItem) item).mMessageId.equals(lookingFor);
        }
        return false;
    }

    @Override
    public void onUnreadMessageCountChanged(ServerConnectionInfo info, String channel, int messageCount, int oldMessageCount) {
        if (channel.equals(mChannelName)) {
            updateMessageList(this::updateUnreadCounter);
        }
    }

    private void reloadStatusMessages() {
        mConnection.getApiInstance().getStatusMessages(100,null,messages->{
            if(messages.getMessages().equals(mStatusMessages))return;
            mStatusMessages=messages.getMessages();
            mStatusAdapter.setMessages(messages);
            if(mRecyclerView!=null)mRecyclerView.scrollToPosition(mStatusAdapter.getItemCount()-1);
        },null);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mConnection == null)
            return;
        final long resumeAt = android.os.SystemClock.elapsedRealtime();
        final boolean wasReleased = mMessagesReleased;
        mIsResumed = true;
        mMainHandler.removeCallbacks(mReleaseOffscreenMessages);
        if (mMessagesReleased && mConnection != null && mChannelName != null) {
            mMessagesReleased = false;
            mMessagesChangedWhilePaused = false;
            reloadMessages(null);
        }
        else if (mChannelName != null && (mMessagesChangedWhilePaused ||
                (isPrivateConversation()))) {
            mMessagesChangedWhilePaused = false;
            reloadMessages(null);
        }
        if(mStatusAdapter!=null)reloadStatusMessages();
        if (mChannelName != null && getParentFragment() instanceof ChatFragment) {
            // Existing offscreen tabs do not call onCreate again. Consume the pending
            // jump when the pager makes this tab visible and reuse its 3-second flash.
            ChatFragment.OneTimeMessageJump messageJump = ((ChatFragment) getParentFragment())
                    .getAndClearMessageJump(mChannelName);
            if (messageJump != null)
                jumpToMessage(messageJump.mMessageId, messageJump.mRevealPresence);
        }
        if (getParentFragment() != null) {
            updateParentCurrentChannel();
            ((ChatFragment) getParentFragment()).scheduleComposerSync();
        }
        if (mConnection != null) {
            mConnection.getNotificationManager().getChannelManager(mChannelName, true).setOpened(getContext(), true);
            mConnection.getNotificationManager().addUnreadMessageCountCallback(this);
            updateUnreadCounter();
            if (mRecyclerView != null)
                mRecyclerView.post(this::updateReadPosition);
            requestMemberRefreshIfNeeded();
            refreshVisibleAwayIndicators();
        }
        if (wasReleased) {
            io.mrarm.irc.util.DiagnosticLog.i("STARTUP", () -> "phase=chat_page_resume channel=" +
                    io.mrarm.irc.util.DiagnosticLog.pseudonym("channel", mChannelName) +
                    " released_window=true resume_elapsed_ms=" +
                    (android.os.SystemClock.elapsedRealtime() - resumeAt));
        }
    }

    @Override
    public void onPause() {
        mIsResumed = false;
        mOffscreenPausedAt = android.os.SystemClock.elapsedRealtime();
        cancelLivePosition();
        mMainHandler.removeCallbacks(mReleaseOffscreenMessages);
        if (mAdapter != null)
            mMainHandler.postDelayed(mReleaseOffscreenMessages, OFFSCREEN_RELEASE_DELAY_MS);
        super.onPause();
        if (mConnection == null)
            return;
        MainActivity activity = (MainActivity) getActivity();
        if (mConnection != null && (activity == null || !activity.isAppExiting()))
            mConnection.getNotificationManager().getChannelManager(mChannelName, true).setOpened(getContext(), false);
        if (mConnection != null && mChannelName != null)
            mConnection.getNotificationManager().getChannelManager(mChannelName, true)
                    .setAtBottom(false);
        if (mConnection != null)
            mConnection.getNotificationManager().removeUnreadMessageCountCallback(this);
    }

    @UiSettingChangeCallback(keys = {ChatSettings.PREF_PRIVATE_PRESENCE_EVENTS_ENABLED})
    private void onPrivatePresenceSettingChanged() {
        if (mConnection != null && mChannelName != null && isPrivateConversation())
            reloadMessages(null);
    }

    @UiSettingChangeCallback(keys = {
            ChatSettings.PREF_FONT,
            ChatSettings.PREF_FONT_SIZE,
            ChatSettings.PREF_STATUS_MESSAGE_MODE,
            // it's enough to only register to the last format preference, as all preferences are always rewritten
            MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT_HOSTNAME
    })
    private void onSettingChanged() {
        if (mAdapter != null) {
            mAdapter.setMessageFont(ChatSettings.getFont(), ChatSettings.getFontSize());
            mAdapter.notifyDataSetChanged();
        }
        if (mStatusAdapter != null) {
            mStatusAdapter.setMessageFont(ChatSettings.getFont(), ChatSettings.getFontSize());
            mStatusAdapter.notifyDataSetChanged();
        }
    }

    private boolean mChannelRefreshScheduled,mParentRefreshPending,mAwayRefreshPending;
    private final Runnable mRefreshChannel=()->{
        final boolean parentPending,awayPending;
        synchronized(this){
            parentPending=mParentRefreshPending;awayPending=mAwayRefreshPending;
            mChannelRefreshScheduled=mParentRefreshPending=mAwayRefreshPending=false;
        }
        if(mDestroyed||!isAdded())return;
        Fragment parent=getParentFragment();
        if(parentPending&&parent instanceof ChatFragment){
            ChatFragment chat=(ChatFragment)parent;
            if(Objects.equals(mChannelName,chat.getCurrentChannel()))
                chat.setCurrentChannelInfo(mChannelTopic,mChannelTopicSetBy==null?null:mChannelTopicSetBy.getNick(),
                        mChannelTopicSetOn,getMergedMembers());
        }
        RecyclerView recyclerView=mRecyclerView;
        if(awayPending&&mIsResumed&&recyclerView!=null&&mAdapter!=null)
            mAdapter.refreshVisibleAwayIndicators(recyclerView);
    };
    // Coalesce roster-derived UI work within one frame-sized window. Never queue each update.
    private synchronized void scheduleChannelRefresh(boolean parent,boolean away){
        if(mConnection==null||mDestroyed)return;
        mParentRefreshPending|=parent;mAwayRefreshPending|=away;
        if(!mChannelRefreshScheduled){
            mChannelRefreshScheduled=true;
            if(!mMainHandler.postDelayed(mRefreshChannel,16L))mChannelRefreshScheduled=false;
        }
    }
    void updateParentCurrentChannel(){scheduleChannelRefresh(true,false);}

    private void updateMessageList(Runnable r) {
        // Chatlib callbacks may arrive from its network thread. Keep every adapter and view
        // mutation on Android's main thread, including while the Fragment view is being rebuilt.
        if (mDestroyed) return;
        mMainHandler.post(() -> {
            if (mDestroyed || !isAdded())
                return;
            r.run();
        });
    }

    public ServerConnectionInfo getConnectionInfo() {
        return mConnection;
    }

    public String getChannelName() {
        return mChannelName;
    }

    public boolean isServerStatus() {
        return mStatusAdapter != null;
    }

    private void scrollToBottom() {
        int i = Math.max(mLayoutManager.findLastVisibleItemPosition(), mLayoutManager.getPendingScrollPosition());
        int count = mAdapter == null ? mStatusAdapter.getItemCount() : mAdapter.getItemCount();
        if(count>0&&i>=count-2)mRecyclerView.scrollToPosition(count-1);
    }

    @Override
    public void onPrivateHistoriesDeleted() {
        mMainHandler.post(()->{
            if(!isAdded()||getView()==null)return;
            if(mChannelName!=null&&mAdapter!=null) {
                if(mIsResumed)reloadMessages(null);
                else mMessagesChangedWhilePaused=true;
            }
        });
    }

    @Override
    public void onMessage(String channel, MessageInfo messageInfo, MessageId messageId) {
        trackVisibleMember(messageInfo);
        // The storage service still records the message while this screen is in the background.
        // Avoid building an unbounded queue of RecyclerView work; reload a bounded window later.
        if (!mIsResumed || mRecyclerView == null) {
            mMessagesChangedWhilePaused = true;
            return;
        }
        updateMessageList(() -> {
            if (!mIsResumed || mRecyclerView == null) {
                mMessagesChangedWhilePaused = true;
                return;
            }
            if(mMessagesChangedWhilePaused) {
                mMessagesChangedWhilePaused=false;
                reloadMessages(null);
                return;
            }
            if (isPrivateConversation()
                    && !Objects.equals(mPrivateHistoryViewToken,
                    SQLiteMessageStorageApi.privateHistoryViewToken(messageId))) {
                // A new live occupant or newly resolved identity may change the
                // authorized row set. Replace the window, never append to an old owner's view.
                reloadMessages(null);
                return;
            }
            if (mLoadNewerIdentifier != null)
                return;
            MessageFilterOptions opt = getFilterOptions();
            if (opt != null) {
                if (opt.restrictToMessageTypes != null &&
                        !opt.restrictToMessageTypes.contains(messageInfo.getType()))
                    return;
                if (opt.excludeMessageTypes != null &&
                        opt.excludeMessageTypes.contains(messageInfo.getType()))
                    return;
            }

            if(mAdapter.getItemCount()>=ChatMessagesAdapter.WINDOW_ITEMS&&
                    mConnection.getApiInstance().getMessageStorageApi() instanceof
                            SQLiteMessageStorageApi&&
                    (mIsLoadingMore||mLayoutManager.findFirstVisibleItemPosition()<120)) {
                // Keep the viewport untouched while reading old messages.
                // The new row is already on disk; continue from the last
                // retained ID when scrolling forward or jumping to latest.
                mLoadNewerIdentifier=SQLiteMessageStorageApi
                        .historyCursor(mAdapter.boundaryMessage(false),true);
                scheduleLivePosition(false);
                return;
            }
            boolean atBottom=(mLiveFollow&&mLivePositionGeneration==mMessageWindowGeneration)
                    ||Math.max(mLayoutManager.findLastVisibleItemPosition(),
                    mLayoutManager.getPendingScrollPosition())>=mAdapter.getItemCount()-2;
            mAdapter.appendMessage(messageInfo, messageId);
            trimMessageWindow(true);
            scheduleLivePosition(atBottom);
        });
    }

    @Override
    public void onMessageUpdated(String channel, MessageInfo message, MessageId id) {
        if (!mIsResumed || mRecyclerView == null) {
            mMessagesChangedWhilePaused = true;
            return;
        }
        updateMessageList(() -> {
            if (!mIsResumed || mRecyclerView == null || mAdapter == null) {
                mMessagesChangedWhilePaused = true;
                return;
            }
            mAdapter.updateMessage(id, message);
        });
    }

    @Override
    public void onStatusMessageChanged(StatusMessageInfo statusMessageInfo) {
        if (!mIsResumed || mRecyclerView == null) {
            return;
        }
        updateMessageList(() -> {
            if (!mIsResumed || mRecyclerView == null || mStatusAdapter == null || mStatusMessages == null) {
                return;
            }
            int position = mStatusMessages.indexOf(statusMessageInfo);
            if (position >= 0) mStatusAdapter.notifyItemChanged(position);
        });
    }

    @Override
    public void onStatusMessage(StatusMessageInfo statusMessageInfo) {
        if (!mIsResumed || mRecyclerView == null) {
            return;
        }
        updateMessageList(() -> {
            if (!mIsResumed || mRecyclerView == null || mStatusAdapter == null || mStatusMessages == null) {
                return;
            }
            if(mStatusMessages.contains(statusMessageInfo))return;
            mStatusAdapter.appendLiveMessage(statusMessageInfo, MAX_LIVE_STATUS_MESSAGES);
            if (statusMessageInfo instanceof MaskFinderStatusMessageInfo) {
                MaskFinderStatusMessageInfo maskRow =
                        (MaskFinderStatusMessageInfo) statusMessageInfo;
                // A 50-line batch is taller than the viewport. Start on its
                // first user; do not immediately jump to the following prompt.
                if (maskRow.kind == MaskFinderStatusMessageInfo.Kind.BATCH)
                    mLayoutManager.scrollToPositionWithOffset(
                            mStatusMessages.size() - 1, 0);
                else if (maskRow.kind != MaskFinderStatusMessageInfo.Kind.CONTINUE)
                    scrollToBottom();
            } else {
                scrollToBottom();
            }
        });
    }

    void refreshVisibleAvatars(ChatMessagesAdapter adapter){
        if(mAdapter==adapter&&mRecyclerView!=null)adapter.refreshVisibleAvatars(mRecyclerView);
    }
    private void refreshVisibleAwayIndicators(){scheduleChannelRefresh(false,true);}

    @Override
    public void onMemberListChanged(List<NickWithPrefix> list) {
        if (mDestroyed) return;
        // Sort once after merging observed nicks, only for the current channel.
        mMembers = new MemberSnapshot(list == null ? Collections.emptyList() : list);
        if(mIsResumed)scheduleChannelRefresh(true,true);
    }

    private void sortMembers(List<NickWithPrefix> list) {
        Collections.sort(list, (NickWithPrefix left, NickWithPrefix right) -> {
            if (left.getNickPrefixes() != null && right.getNickPrefixes() != null) {
                char leftPrefix = left.getNickPrefixes().get(0);
                char rightPrefix = right.getNickPrefixes().get(0);
                for (char c : ((ServerConnectionApi) mConnection.getApiInstance())
                        .getServerConnectionData().getSupportList().getSupportedNickPrefixes()) {
                    if (leftPrefix == c && rightPrefix != c)
                        return -1;
                    if (rightPrefix == c && leftPrefix != c)
                        return 1;
                }
            } else if (left.getNickPrefixes() != null || right.getNickPrefixes() != null)
                return left.getNickPrefixes() != null ? -1 : 1;
            return left.getNick().compareToIgnoreCase(right.getNick());
        });
    }

    private List<NickWithPrefix> getMergedMembers() {
        Map<String, NickWithPrefix> merged = new LinkedHashMap<>();
        for(NickWithPrefix member:mMembers.members){
            if(member!=null&&member.getNick()!=null)
                merged.put(member.getNick().toLowerCase(Locale.ROOT),member);
        }
        if (mConnection != null && mChannelName != null) {
            for (String nick : mConnection.getChatUIData().getOrCreateChannelData(mChannelName)
                    .getObservedNicks()) {
                String key = nick.toLowerCase(Locale.ROOT);
                if (!merged.containsKey(key))
                    merged.put(key, new NickWithPrefix(nick, null));
            }
        }
        List<NickWithPrefix> result = new ArrayList<>(merged.values());
        sortMembers(result);
        return result;
    }

    private void trackVisibleMember(MessageInfo message) {
        if (message == null || mConnection == null || mChannelName == null)
            return;
        ChannelUIData data = mConnection.getChatUIData().getOrCreateChannelData(mChannelName);
        MessageSenderInfo sender = message.getSender();
        String nick = sender != null ? sender.getNick() : null;
        boolean changed = false;
        switch (message.getType()) {
            case NORMAL:
            case NOTICE:
            case ME:
            case JOIN:
                if (nick != null && isNickInMemberList(nick))
                    break;
                changed = data.observeNick(nick);
                break;
            case PART:
            case QUIT:
                changed = data.forgetNick(nick);
                break;
            case NICK_CHANGE:
                changed = data.renameNick(nick, ((NickChangeMessageInfo) message).getNewNick());
                break;
            case KICK:
                changed = data.forgetNick(((KickMessageInfo) message).getKickedNick());
                break;
            default:
                break;
        }
        if (changed && mIsResumed)
            updateParentCurrentChannel();
    }

    private boolean isNickInMemberList(String nick) {
        return mMembers.contains(nick);
    }

    private void requestMemberRefreshIfNeeded() {
        if (mConnection == null || mChannelName == null || !mConnection.isConnected() ||
                !(mConnection.getApiInstance() instanceof IRCConnection))
            return;
        ServerConnectionApi api = (ServerConnectionApi) mConnection.getApiInstance();
        if (mChannelName.isEmpty() || !api.getServerConnectionData().getSupportList()
                .getSupportedChannelTypes().contains(mChannelName.charAt(0)))
            return;
        ChannelUIData data = mConnection.getChatUIData().getOrCreateChannelData(mChannelName);
        if (!data.shouldRefreshMembers(System.currentTimeMillis(), 60_000L))
            return;
        ((IRCConnection) mConnection.getApiInstance()).sendCommandRaw(
                "NAMES " + mChannelName, null, null);
    }

    @Override
    public void onTopicChanged(String topic, MessageSenderInfo topicSetBy, Date topicSetOn) {
        mChannelTopic = topic;
        mChannelTopicSetBy = topicSetBy;
        mChannelTopicSetOn = topicSetOn;
        if (mIsResumed)
            updateParentCurrentChannel();
    }

    private void confirmDeleteSelectedMessages(ChatSelectTouchListener selection, int start,
                                               int end) {
        List<MessageId> messageIds = mAdapter.getMessageIdsInRange(start, end);
        int count = messageIds.size();
        if (count == 0)
            return;
        new AlertDialog.Builder(getContext())
                .setTitle(R.string.action_delete_confirm_title)
                .setMessage(getResources().getQuantityString(R.plurals.message_delete_confirm, count,
                        count) + "\n\n" + getResources().getString(R.string.message_delete_confirm_note))
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    // The window may have moved while the confirmation was open.
                    // Hide only the same IDs that will actually be deleted.
                    mAdapter.hideMessages(messageIds);
                    mConnection.getApiInstance().getMessageStorageApi().deleteMessages(mChannelName,
                            messageIds, null, null);
                    selection.clearSelection();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

}
