package io.mrarm.irc.chat;
import io.mrarm.chatlib.dto.MessageInfo.MessageType;
import androidx.recyclerview.widget.RecyclerView.ViewHolder;
import io.mrarm.irc.identity.IdentityArchive;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.Typeface;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.app.Dialog;
import android.widget.TextView;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.text.style.ForegroundColorSpan;
import android.util.LruCache;
import android.os.Handler;
import android.os.Looper;
import java.util.HashSet;
import java.util.Set;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi;
import io.mrarm.chatlib.android.storage.SQLiteMessageStorageApi.ReplyOriginal;
import io.mrarm.chatlib.message.MessageStorageApi;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;

import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.irc.NotificationManager;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.chatlib.user.UserInfo;
import io.mrarm.irc.R;
import android.os.Trace;
import android.os.SystemClock;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.ReplySwipeSettings;
import io.mrarm.irc.irc.CallerIdAcceptManager;
import io.mrarm.irc.util.AlignToPointSpan;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.irc.util.MessageBuilder;
import io.mrarm.irc.dialog.UserBottomSheetDialog;
import io.mrarm.irc.dialog.NicknameContextMenu;
import io.mrarm.irc.util.SwipeableLongClickableSpan;
import io.mrarm.irc.util.SelectableLinkMovementMethod;
import io.mrarm.irc.util.StyledAttributesHelper;
import io.mrarm.irc.util.IRCColorUtils;
import io.mrarm.irc.util.InitialAvatarDrawable;
import io.mrarm.irc.util.SimosnapAvatarLoader;
import io.mrarm.irc.util.SimosnapAvatarManager;
import io.mrarm.irc.view.RightClockMessageTextView;
import io.mrarm.irc.view.CircularImageView;

public class ChatMessagesAdapter extends RecyclerView.Adapter<ViewHolder>
        implements ChatSelectTouchListener.AdapterInterface {

    private static final int TYPE_MESSAGE = 0;
    private static final int TYPE_DAY_MARKER = 1;
    private static final int TYPE_MESSAGE_WITH_NEW_MESSAGE_MARKER = 2;
    static final int WINDOW_ITEMS = 500;
    // Reclaim one page at a time rather than shifting 500 items on every live row.
    private static final int WINDOW_RETAIN_ITEMS = 400;

    private ChatMessagesFragment mFragment;
    private List<Item> mMessages;
    private List<Item> mPrependedMessages;
    private final java.util.Map<MessageId,Integer> mMessagePositions=new java.util.HashMap<>();
    private ChatSelectTouchListener mSelectListener;
    private Drawable mMessageFlashBackground;
    private Typeface mTypeface;
    private int mFontSize;
    private long mItemIdOffset = -1000000000L;

    // Used to display the day marker
    private int mFirstMessageDay = -1;
    private int mLastMessageDay = -1;

    private MessageId mNewMessagesStart;
    private static final ReplyOriginal MISSING_REPLY = new ReplyOriginal(null, null);
    private final LruCache<String, ReplyOriginal> mReplyCache = new LruCache<>(128);
    private final Set<String> mReplyPending = new HashSet<>();
    private final Handler mReplyHandler = new Handler(Looper.getMainLooper());
    private int mReplyGeneration;

    void clearReplyLookup() {
        mReplyGeneration++;
        mReplyCache.evictAll();
        mReplyPending.clear();
    }

    private ReplyOriginal findLoadedOriginal(MessageItem reply) {
        String reference = reply.mMessage.getReplyToIrcMessageId();
        int index = findMessageWithId(reply.mMessageId);
        for (int i = index - 1; i >= 0; i--) {
            Item entry = getMessage(i);
            if (!(entry instanceof MessageItem))
                continue;
            MessageItem candidate = (MessageItem) entry;
            MessageInfo original = candidate.mMessage;
            if (!candidate.mHidden && reference.equals(original.getIrcMessageId())
                    && original.isStatusMessage() == reply.mMessage.isStatusMessage()
                    && original.getSender() != null && original.getMessage() != null)
                return new ReplyOriginal(candidate.mMessageId, original);
        }
        return null;
    }

    private ReplyOriginal resolveReply(MessageItem item) {
        ReplyOriginal loaded = findLoadedOriginal(item);
        if (loaded != null)
            return loaded;
        String key = item.mMessageId.toString();
        ReplyOriginal cached = mReplyCache.get(key);
        if (cached != null)
            return cached;
        if (mReplyPending.contains(key))
            return null;
        if (mReplyPending.size() >= 24 || mFragment.getConnectionInfo() == null
                || mFragment.getConnectionInfo().getApiInstance() == null)
            return MISSING_REPLY;
        MessageStorageApi storage = mFragment.getConnectionInfo().getApiInstance().getMessageStorageApi();
        if (!(storage instanceof SQLiteMessageStorageApi))
            return MISSING_REPLY;
        mReplyPending.add(key);
        int generation = mReplyGeneration;
        ((SQLiteMessageStorageApi) storage).findReplyOriginal(mFragment.getChannelName(),
                item.mMessageId, item.mMessage.getReplyToIrcMessageId(), item.mMessage.isStatusMessage(),
                result -> mReplyHandler.post(() -> finishReplyLookup(item, key, generation, result)),
                error -> mReplyHandler.post(() -> finishReplyLookup(item, key, generation, null)));
        return null;
    }

    private void finishReplyLookup(MessageItem item, String key, int generation, ReplyOriginal result) {
        if (generation != mReplyGeneration)
            return;
        mReplyPending.remove(key);
        mReplyCache.put(key, result == null ? MISSING_REPLY : result);
        int position = findMessageWithId(item.mMessageId);
        if (position >= 0)
            notifyItemChanged(position);
    }

    public ChatMessagesAdapter(ChatMessagesFragment fragment, List<MessageInfo> messages,
                               List<MessageId> messageIds) {
        mFragment = fragment;
        StyledAttributesHelper attributes = StyledAttributesHelper.obtainStyledAttributes(
                fragment.getContext(), new int[] { R.attr.colorControlHighlight });
        mMessageFlashBackground = new ColorDrawable(attributes.getColor(R.attr.colorControlHighlight,
                0));
        attributes.recycle();
        setMessages(messages, messageIds);
        setHasStableIds(true);
        if (MessageBuilder.getInstance(fragment.getContext()).getMessageCustomAvatars())
            SimosnapAvatarManager.requestChannelAccounts(fragment.getConnectionInfo(),
                    fragment.getChannelName(), ()->fragment.refreshVisibleAvatars(this));
    }

    public void setNewMessagesStart(MessageId start) {
        if(java.util.Objects.equals(start,mNewMessagesStart))return;
        int oldi = findMessageWithId(mNewMessagesStart);
        mNewMessagesStart = start;
        int i = findMessageWithId(start);
        if (oldi != -1)
            notifyItemChanged(oldi);
        if (i != -1)
            notifyItemChanged(i);
    }

    public MessageId getNewMessagesStart() {
        return mNewMessagesStart;
    }

    public void setMessageFont(Typeface typeface, int fontSize) {
        mTypeface = typeface;
        mFontSize = fontSize;
    }

    public Item getMessage(int index) {
        if(index<0)return null;
        if (index < mPrependedMessages.size())
            return mPrependedMessages.get(mPrependedMessages.size() - 1 - index);
        index -= mPrependedMessages.size();
        if (index < mMessages.size())
            return mMessages.get(index);
        return null;
    }

    public int findMessageWithId(MessageId id){
        Integer position=id==null?null:mMessagePositions.get(id);
        return position==null?-1:position;
    }

    // Only structural window changes rebuild the bounded index; live appends are O(1).
    private void rebuildMessagePositions(){
        mMessagePositions.clear();
        for(int i=0;i<getItemCount();i++){
            Item item=getMessage(i);
            if(item instanceof MessageItem)mMessagePositions.put(((MessageItem)item).mMessageId,i);
        }
    }

    public void updateMessage(MessageId id, MessageInfo message) {
        int position = findMessageWithId(id);
        if (position < 0) return;
        ((MessageItem) getMessage(position)).mMessage = message;
        notifyItemChanged(position);
    }

    public void flashMessage(RecyclerView recyclerView, int position) {
        if (position < 0 || position >= getItemCount())
            return;
        long itemId = getItemId(position);
        setMessageFlashHighlighted(recyclerView, itemId, true);
        // Three pulses, with a longer final hold so a navigated mention is easy to find.
        recyclerView.postDelayed(() -> setMessageFlashHighlighted(recyclerView, itemId, false), 500L);
        recyclerView.postDelayed(() -> setMessageFlashHighlighted(recyclerView, itemId, true), 800L);
        recyclerView.postDelayed(() -> setMessageFlashHighlighted(recyclerView, itemId, false), 1300L);
        recyclerView.postDelayed(() -> setMessageFlashHighlighted(recyclerView, itemId, true), 1600L);
        recyclerView.postDelayed(() -> setMessageFlashHighlighted(recyclerView, itemId, false), 3000L);
    }

    private void setMessageFlashHighlighted(RecyclerView recyclerView, long itemId,
                                             boolean highlighted) {
        ViewHolder holder = recyclerView.findViewHolderForItemId(itemId);
        if (holder != null)
            holder.itemView.setBackground(highlighted
                    ? mMessageFlashBackground.getConstantState().newDrawable() : null);
    }

    private void deleteMessageInternal(int index) {
        if (index < mPrependedMessages.size()) {
            mPrependedMessages.remove(mPrependedMessages.size() - 1 - index);
        } else {
            index -= mPrependedMessages.size();
            if (index < mMessages.size())
                mMessages.remove(index);
        }
    }

    private int appendMessageInternal(MessageInfo m,MessageId mi){
        int added=insertMessage(m,mi,false);
        if(mi!=null)mMessagePositions.put(mi,getItemCount()-1);
        return added;
    }
    private int prependMessageInternal(MessageInfo m,MessageId mi){return insertMessage(m,mi,true);}
    private int insertMessage(MessageInfo m,MessageId mi,boolean prepend){
        int day=getDayInt(m.getDate());
        List<Item> list=prepend?mPrependedMessages:mMessages;
        boolean marker=day!=(prepend?mFirstMessageDay:mLastMessageDay);
        if(marker)list.add(new DayMarkerItem(day));
        if(prepend){if(mLastMessageDay==-1)mLastMessageDay=day;mFirstMessageDay=day;}
        else{if(mFirstMessageDay==-1)mFirstMessageDay=day;mLastMessageDay=day;}
        list.add(new MessageItem(m,mi));
        return marker?2:1;
    }

    public void appendMessage(MessageInfo m, MessageId mi) {
        if(findMessageWithId(mi)>=0)return;
        int appendAt=getItemCount();
        int count=appendMessageInternal(m,mi);
        notifyItemRangeInserted(appendAt,count);
    }

    /** Return the physical boundary, ignoring visual day markers. */
    MessageId boundaryMessage(boolean first) {
        for(int i=first?0:getItemCount()-1;i>=0&&i<getItemCount();i+=first?1:-1) {
            Item entry=getMessage(i);
            if(entry instanceof MessageItem)return ((MessageItem)entry).mMessageId;
        }
        return null;
    }

    /** Release the opposite edge of the loaded window, retaining the stable
     * IDs of all surviving messages. The fragment owns the reload cursors. */
    boolean trimWindow(boolean fromStart) {
        int count=getItemCount();
        if(count<=WINDOW_ITEMS)return false;
        List<Item> retained=new ArrayList<>(WINDOW_ITEMS);
        int[] bounds=windowBounds(count,fromStart,i->getMessage(i) instanceof MessageItem);
        int start=bounds[0],end=bounds[1];
        for(int i=start;i<end;i++)retained.add(getMessage(i));
        if(retained.isEmpty())return false;
        mPrependedMessages=new ArrayList<>();
        mMessages=retained;
        rebuildMessagePositions();
        mFirstMessageDay=-1;mLastMessageDay=-1;
        for(Item item:retained)if(item instanceof MessageItem) {
            int day=getDayInt(((MessageItem)item).mMessage.getDate());
            if(mFirstMessageDay==-1)mFirstMessageDay=day;
            mLastMessageDay=day;
        }
        if(fromStart) {
            mItemIdOffset-=start;
            notifyItemRangeRemoved(0,start);
            if(mMessages.get(0) instanceof MessageItem) {
                mMessages.add(0,new DayMarkerItem(mFirstMessageDay));
                rebuildMessagePositions();
                mItemIdOffset++;
                notifyItemInserted(0);
            }
        } else notifyItemRangeRemoved(end,count-end);
        return true;
    }

    static int[] windowBounds(int count,boolean fromStart,java.util.function.IntPredicate message) {
        if(count<=WINDOW_ITEMS)return new int[]{0,count};
        int start=fromStart?count-WINDOW_RETAIN_ITEMS:0,end=fromStart?count:WINDOW_RETAIN_ITEMS;
        // Reserve room for a date marker when the new first row is a message.
        if(fromStart&&message.test(start))start++;
        if(!fromStart)while(end>start&&!message.test(end-1))end--;
        return new int[]{start,end};
    }

    public void setMessages(List<MessageInfo> messages, List<MessageId> messageIds) {
        resetLists();
        int n = messages.size();
        for (int i = 0; i < n; i++)
            appendMessageInternal(messages.get(i), messageIds.get(i));
        notifyDataSetChanged();
    }

    /** Releases rendered message objects; the SQLite history remains untouched. */
    public void releaseMessages() {
        int previousCount = getItemCount();
        resetLists();
        if (previousCount > 0)
            notifyItemRangeRemoved(0, previousCount);
    }

    private void resetLists(){
        clearReplyLookup();mMessages=new ArrayList<>();mPrependedMessages=new ArrayList<>();mMessagePositions.clear();
        mFirstMessageDay=mLastMessageDay=-1;
    }

    public void addMessagesToTop(List<MessageInfo> messages, List<MessageId> messageIds) {
        if (messages.size() == 0)
            return;
        if (getMessage(0) instanceof DayMarkerItem) {
            deleteMessageInternal(0);
            rebuildMessagePositions();
            notifyItemRangeRemoved(0, 1);
            mItemIdOffset -= 1;
        }
        int cnt = 0;
        for (int i = messages.size() - 1; i >= 0; --i)
            cnt += prependMessageInternal(messages.get(i), messageIds.get(i));
        mPrependedMessages.add(new DayMarkerItem(mFirstMessageDay));
        rebuildMessagePositions();
        ++cnt;
        mItemIdOffset += cnt;
        notifyItemRangeInserted(0, cnt);
    }

    public void addMessagesToBottom(List<MessageInfo> messages, List<MessageId> messageIds) {
        if (messages.size() == 0)
            return;
        int appendAt = getItemCount();
        int cnt = 0;
        int n = messages.size();
        for (int i = 0; i < n; i++)
            cnt += appendMessageInternal(messages.get(i), messageIds.get(i));
        notifyItemRangeInserted(appendAt, cnt);
    }

    public boolean hasMessages() {
        return mMessages != null && (mMessages.size() > 0 || mPrependedMessages.size() > 0);
    }

    public void setSelectListener(ChatSelectTouchListener selectListener) {
        mSelectListener = selectListener;
    }

    public List<MessageId> getMessageIdsInRange(int start, int end) {
        List<MessageId> ret = new ArrayList<>();
        for (int i = start; i <= end; i++) {
            Item item = getMessage(i);
            if (item instanceof MessageItem)
                ret.add(((MessageItem) item).mMessageId);
        }
        return ret;
    }

    public void hideMessages(java.util.List<MessageId> ids) {
        clearReplyLookup();
        for(MessageId id:ids) {
            int position=findMessageWithId(id);
            if(position>=0) {
                ((MessageItem)getMessage(position)).mHidden=true;
                notifyItemChanged(position);
            }
        }
    }

    @Override
    public ViewHolder onCreateViewHolder(ViewGroup viewGroup, int viewType) {
        if (viewType == TYPE_MESSAGE) {
            View view = LayoutInflater.from(viewGroup.getContext())
                    .inflate(R.layout.chat_message, viewGroup, false);
            return new MessageHolder(view);
        }
        if (viewType == TYPE_MESSAGE_WITH_NEW_MESSAGE_MARKER) {
            View view = LayoutInflater.from(viewGroup.getContext())
                    .inflate(R.layout.chat_new_messages_marker, viewGroup, false);
            return new MessageHolder(view);
        }
        if (viewType == TYPE_DAY_MARKER) {
            View view = LayoutInflater.from(viewGroup.getContext())
                    .inflate(R.layout.chat_day_marker, viewGroup, false);
            return new DayMarkerHolder(view);
        }
        return null;
    }

    @Override
    public void onViewAttachedToWindow(ViewHolder holder){
        super.onViewAttachedToWindow(holder);
        if(holder instanceof MessageHolder)((MessageHolder)holder).refreshAvatar();
    }
    void refreshVisibleAvatars(RecyclerView recycler){
        for(int i=0;i<recycler.getChildCount();i++){
            ViewHolder holder=recycler.getChildViewHolder(recycler.getChildAt(i));
            if(holder instanceof MessageHolder)((MessageHolder)holder).refreshAvatar();
        }
    }

    @Override
    public void onViewRecycled(ViewHolder holder) {
        if(holder instanceof MessageHolder)((MessageHolder)holder).cancelAvatar();
        super.onViewRecycled(holder);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        Trace.beginSection("TIARCA.bind");try {
        int viewType = holder.getItemViewType();
        Object msg = getMessage(position);
        if (viewType == TYPE_MESSAGE || viewType == TYPE_MESSAGE_WITH_NEW_MESSAGE_MARKER) {
            ((MessageHolder) holder).bind((MessageItem) msg);
        } else if (viewType == TYPE_DAY_MARKER) {
            ((DayMarkerHolder) holder).bind((DayMarkerItem) msg);
        }
    } finally {Trace.endSection();}
        }

    @Override
    public CharSequence getTextAt(int position) {
        Object msg = getMessage(position);
        if (msg instanceof MessageItem) {
            MessageInfo message = ((MessageItem) msg).mMessage;
            return RightClockMessageTextView.getDisplayedMessageText(
                    mFragment.getContext(),renderMessage(message,null));
        } else if (msg instanceof DayMarkerItem) {
            return ((DayMarkerItem) msg).getMessageText(mFragment.getContext());
        }
        return null;
    }

    private CharSequence renderMessage(MessageInfo m,MessageBuilder.NickClickSpanFactory f){
        MessageBuilder b=MessageBuilder.getInstance(mFragment.getContext());
        return NotificationManager.getInstance().shouldMessageUseMentionFormatting(
                mFragment.getConnectionInfo(),mFragment.getChannelName(),m)?
                b.buildMessageWithMention(m,f):b.buildMessage(m,f);
    }

    @Override
    public int getItemCount() {
        return mPrependedMessages.size() + mMessages.size();
    }

    @Override
    public int getItemViewType(int position) {
        Object m = getMessage(position);
        if (m instanceof MessageItem) {
            if (((MessageItem) m).mMessageId.equals(mNewMessagesStart))
                return TYPE_MESSAGE_WITH_NEW_MESSAGE_MARKER;
            return TYPE_MESSAGE;
        }
        if (m instanceof DayMarkerItem)
            return TYPE_DAY_MARKER;
        return 0;
    }

    @Override
    public long getItemId(int position) {
        return position - mItemIdOffset;
    }

    @Override
    public int getItemPosition(long id) {
        long position=id+mItemIdOffset;
        return position>=0&&position<getItemCount()?(int)position:RecyclerView.NO_POSITION;
    }

    /** Refresh only the currently attached avatars after an IRC AWAY-NOTIFY change. */
    public void refreshVisibleAwayIndicators(RecyclerView recyclerView) {
        // Multiple visible messages from one nick share a single lookup per refresh.
        java.util.Map<String, Boolean> away = new java.util.HashMap<>();
        for (int i = 0; i < recyclerView.getChildCount(); i++) {
            ViewHolder holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(i));
            if (holder instanceof MessageHolder) {
                CircularImageView avatar = ((MessageHolder) holder).mAvatar;
                Object nick = avatar.getTag();
                avatar.setAwayIndicatorVisible(nick instanceof String &&
                        away.computeIfAbsent((String) nick, this::isAway));
            }
        }
    }

    private boolean isAway(String nick) {
        ServerConnectionInfo connection = mFragment.getConnectionInfo();
        if (nick == null || connection == null || connection.getApiInstance() == null)
            return false;
        try {
            UserInfo user = connection.getApiInstance().getUserInfoApi()
                    .getUser(nick, null, null, null, null).get();
            return user != null && user.isAway();
        } catch (Exception ignored) {
            return false;
        }
    }

    public class MessageHolder extends ViewHolder {

        private TextView mText;
        private CircularImageView mAvatar;
        private Object mAvatarBinding;
        private Runnable mCancelHistoricalAvatar;
        private MessageInfo mHistoricalMessage;
        private String[] mAppearance;
        private long mHistoricalGeneration,mHistoricalRevision,mHistoricalAt;
        private View mReplyQuote;
        private TextView mReplyText;
        private MessageItem mBoundItem;
        private ReplySwipeTouchListener mReplySwipe;
        private ViewGroup.LayoutParams mDefaultLayoutParams;

        public MessageHolder(View v) {
            super(v);
            mDefaultLayoutParams = v.getLayoutParams();
            mText = v.findViewById(R.id.chat_message);
            mAvatar = v.findViewById(R.id.chat_message_avatar);
            mReplyQuote = v.findViewById(R.id.chat_reply_quote);
            mReplyText = v.findViewById(R.id.chat_reply_text);
            mReplySwipe = new ReplySwipeTouchListener(mText,
                    right -> !"none".equals(getBodySwipeAction(right)),
                    this::performBodySwipe);
            mText.setOnTouchListener(mReplySwipe);
            mAvatar.setOnClickListener(view -> {
                Object tag = view.getTag();
                if (tag instanceof String)
                    showUserDetails(view, (String) tag);
            });
            mAvatar.setOnLongClickListener(view -> {
                Object tag = view.getTag();
                if (tag instanceof String) {
                    NicknameContextMenu.show(view.getContext(), mFragment.getConnectionInfo(),
                            (String) tag, mFragment.getChannelName(), replyActionFor((String) tag));
                    return true;
                }
                return false;
            });
            mText.setOnLongClickListener((View view) -> {
                if (mSelectListener != null)
                    mSelectListener.startLongPressSelect();
                return true;
            });
            SelectableLinkMovementMethod.install(mText);
        }

        private String boundSenderNick() {
            if (mBoundItem == null || mBoundItem.mHidden || mBoundItem.mMessage == null
                    || mBoundItem.mMessage.getSender() == null)
                return null;
            return mBoundItem.mMessage.getSender().getNick();
        }

        private boolean isChannelConversation() {
            return NicknameContextMenu.isChannel(mFragment.getConnectionInfo(),
                    mFragment.getChannelName());
        }

        private String getBodySwipeAction(boolean right) {
            if (mSelectListener != null && mSelectListener.hasActiveSelection())
                return "none";
            String nick = boundSenderNick();
            if (nick == null || nick.isEmpty())
                return "none";
            // Do not turn status-targeted messages or IRC events into body gestures.
            MessageInfo message = mBoundItem.mMessage;
            if (message.isStatusMessage() ||
                    (message.getType() != MessageType.NORMAL
                    && message.getType() != MessageType.ME))
                return "none";
            ReplySwipeSettings.migrateLegacyIfNeeded(DefaultPreferences.get(mText.getContext()));
            String action = isChannelConversation()
                    ? (right ? ChatSettings.getBodySwipeRightChannelAction()
                             : ChatSettings.getBodySwipeLeftChannelAction())
                    : (right ? ChatSettings.getBodySwipeRightPrivateAction()
                             : ChatSettings.getBodySwipeLeftPrivateAction());
            return "reply".equals(action) && !canReplyBoundItem() ? "none" : action;
        }

        private boolean performBodySwipe(boolean right) {
            String action = getBodySwipeAction(right);
            if ("reply".equals(action))
                return replyBoundItem();
            String nick = boundSenderNick();
            return !"none".equals(action) && nick != null
                    && performNicknameSwipeAction(mText, nick, action);
        }

        private boolean performNicknameSwipeAction(View widget, String nick, String action) {
            if ("details".equals(action)) {
                showUserDetails(widget, nick);
                return true;
            }
            if ("insert_nick".equals(action)) {
                if (mFragment.getParentFragment() instanceof ChatFragment) {
                    ChatFragment parent = (ChatFragment) mFragment.getParentFragment();
                    if (parent.getSendMessageHelper() != null) {
                        parent.getSendMessageHelper().insertNicknameAsTabCompletion(nick);
                        return true;
                    }
                }
                return false;
            }
            return NicknameContextMenu.performQuickAction(widget.getContext(),
                    mFragment.getConnectionInfo(), nick, mFragment.getChannelName(), action);
        }

        private boolean canReplyBoundItem() {
            return mBoundItem != null && !mBoundItem.mHidden && mFragment.canReplyTo(mBoundItem.mMessage);
        }

        private boolean replyBoundItem() {
            return canReplyBoundItem() && mFragment.beginReply(mBoundItem.mMessage);
        }

        private Runnable replyActionFor(String nick) {
            if (!canReplyBoundItem() || !nick.equalsIgnoreCase(mBoundItem.mMessage.getSender().getNick()))
                return null;
            // Capture the message, not the recyclable holder.
            MessageInfo original = mBoundItem.mMessage;
            return () -> mFragment.beginReply(original);
        }

        private ClickableSpan createNickClickSpan(String nick) {
            if (nick == null || nick.isEmpty())
                return null;
            return new SwipeableLongClickableSpan() {
                @Override
                public void onClick(@NonNull View widget) {
                    handleNicknameTap(widget, nick);
                }

                @Override
                public boolean onLongClick(@NonNull View widget) {
                    NicknameContextMenu.show(widget.getContext(), mFragment.getConnectionInfo(), nick,
                            mFragment.getChannelName(), replyActionFor(nick));
                    return true;
                }

                @Override
                public String getSwipeAction(boolean right) {
                    if (mSelectListener != null && mSelectListener.hasActiveSelection())
                        return "none";
                    ReplySwipeSettings.migrateLegacyIfNeeded(DefaultPreferences.get(mText.getContext()));
                    boolean channel = isChannelConversation();
                    String action = channel
                            ? (right ? ChatSettings.getNickSwipeRightChannelAction()
                                     : ChatSettings.getNickSwipeLeftChannelAction())
                            : (right ? ChatSettings.getNickSwipeRightPrivateAction()
                                     : ChatSettings.getNickSwipeLeftPrivateAction());
                    return "reply".equals(action) && replyActionFor(nick) == null ? "none" : action;
                }

                @Override
                public boolean onSwipe(@NonNull View widget, boolean right) {
                    if ("reply".equals(getSwipeAction(right))) {
                        Runnable action = replyActionFor(nick);
                        if (action == null)
                            return false;
                        action.run();
                        return true;
                    }
                    String action = getSwipeAction(right);
                    return !"none".equals(action) && performNicknameSwipeAction(widget, nick, action);
                }

                @Override
                public void updateDrawState(@NonNull TextPaint ds) {
                    // Preserve the existing nickname colour and avoid adding an underline.
                    ds.setUnderlineText(false);
                }
            };
        }

        private void handleNicknameTap(View source, String nick) {
            String action = ChatSettings.getNickTapAction();
            if ("insert_nick".equals(action)) {
                if (mFragment.getParentFragment() instanceof ChatFragment) {
                    ChatFragment parent = (ChatFragment) mFragment.getParentFragment();
                    if (parent.getSendMessageHelper() != null)
                        parent.getSendMessageHelper().insertNicknameAsTabCompletion(nick);
                }
                return;
            }
            if ("private".equals(action)) {
                CallerIdAcceptManager.acceptOutgoingPrivateConversation(
                        mFragment.getConnectionInfo(), nick);
                if (source.getContext() instanceof MainActivity)
                    ((MainActivity) source.getContext()).openDirectConversationForSharing(
                            mFragment.getConnectionInfo(), nick);
                else
                    mFragment.getConnectionInfo().addStoredConversation(nick);
                return;
            }
            showUserDetails(source, nick);
        }

        private void showUserDetails(View source, String nick) {
            UserBottomSheetDialog dialog = new UserBottomSheetDialog(source.getContext());
            dialog.setConnection(mFragment.getConnectionInfo());
            dialog.setSourceChannel(mFragment.getChannelName());
            dialog.requestData(nick, mFragment.getConnectionInfo().getApiInstance());
            Dialog shownDialog = dialog.show();
            if (mFragment.getActivity() instanceof MainActivity)
                ((MainActivity) mFragment.getActivity()).setFragmentDialog(shownDialog);
        }

        public void bind(MessageItem item) {
            if (mBoundItem != item) mReplySwipe.reset();
            mBoundItem = item;
            itemView.setVisibility(item.mHidden ? View.GONE : View.VISIBLE);
            if (item.mHidden)
                itemView.setLayoutParams(new RecyclerView.LayoutParams(0, 0));
            else if (itemView.getLayoutParams() != mDefaultLayoutParams)
                itemView.setLayoutParams(mDefaultLayoutParams);
            MessageInfo message = item.mMessage;
            if (mText instanceof RightClockMessageTextView)
                ((RightClockMessageTextView) mText).setOutgoingStatus(message);
            if (mTypeface != null)
                mText.setTypeface(mTypeface);
            if (mFontSize != -1)
                mText.setTextSize(TypedValue.COMPLEX_UNIT_SP, mFontSize);

            renderText(message);
            bindAvatar(message);

            bindReplyQuote(item);

            if (mSelectListener != null) {
                int position = getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION)
                    mSelectListener.applySelectionTo(itemView, position);
            }
        }

        private void bindReplyQuote(MessageItem item) {
            mReplyQuote.setOnClickListener(null);
            mReplyQuote.setClickable(false);
            mReplyQuote.setFocusable(false);
            mReplyQuote.setVisibility(View.GONE);
            mReplyText.setText(null);
            if (item.mHidden || item.mMessage.getReplyToIrcMessageId() == null)
                return;
            mReplyQuote.setVisibility(View.VISIBLE);
            mReplyText.setTypeface(mText.getTypeface());
            mReplyText.setTextSize(TypedValue.COMPLEX_UNIT_PX, mText.getTextSize() * 0.9f);
            ReplyOriginal original = resolveReply(item);
            if (original == null || original == MISSING_REPLY) {
                mReplyText.setText(original == null ? R.string.reply_original_loading
                        : R.string.reply_original_unavailable);
                return;
            }
            String nick = original.message.getSender().getNick();
            if (nick == null)
                nick = "";
            SpannableStringBuilder quote = new SpannableStringBuilder(nick);
            if (!nick.isEmpty()) {
                quote.setSpan(new StyleSpan(Typeface.BOLD), 0, nick.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                quote.setSpan(new ForegroundColorSpan(IRCColorUtils.getMessageNickColor(mText.getContext(),original.message)),
                        0, nick.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                quote.append('\n');
            }
            quote.append(ReplyQuotePreview.plainText(original.message.getMessage()));
            mReplyText.setText(quote);
            mReplyQuote.setOnClickListener(v -> mFragment.jumpToReplyOriginal(original.id));
            mReplyQuote.setClickable(true);
            mReplyQuote.setFocusable(true);
        }

        private boolean currentAppearance(MessageInfo message){
            return mHistoricalMessage==message&&mHistoricalGeneration==IdentityArchive.generation()
                    &&mHistoricalRevision==IdentityArchive.moderationRevision()
                    &&SystemClock.elapsedRealtime()-mHistoricalAt<15000;
        }
        private void refreshAvatar(){
            if(mBoundItem!=null&&!mBoundItem.mHidden&&!currentAppearance(mBoundItem.mMessage))
                bindAvatar(mBoundItem.mMessage);
        }
        private void cancelAvatar(){
            mAvatarBinding=null;mHistoricalMessage=null;mAppearance=null;
            if(mCancelHistoricalAvatar!=null)mCancelHistoricalAvatar.run();
            mCancelHistoricalAvatar=null;
            SimosnapAvatarLoader.clear(mAvatar,null);
        }
        private void bindAvatar(MessageInfo message){
            if(currentAppearance(message)){paintAvatar(message,mAppearance);return;}
            if(mCancelHistoricalAvatar!=null)mCancelHistoricalAvatar.run();
            mHistoricalMessage=message;mAppearance=null;
            mHistoricalGeneration=IdentityArchive.generation();
            mHistoricalRevision=IdentityArchive.moderationRevision();
            mHistoricalAt=SystemClock.elapsedRealtime();
            mAvatarBinding=null;mCancelHistoricalAvatar=null;
            boolean photo=paintAvatar(message,null);
            if(message.getSender()==null||message.getOutgoingId()!=null||!message.isChatMessage()
                    ||(message.getColorIdentityId()>0&&!photo))return;
            Object binding=new Object();mAvatarBinding=binding;
            mCancelHistoricalAvatar=SimosnapAvatarManager.resolveAppearance(mFragment.getConnectionInfo(),message,value->{
                if(value!=null&&binding==mAvatarBinding&&mBoundItem!=null&&mBoundItem.mMessage==message){
                    mAppearance=value;
                    if(message.getColorIdentityId()==0&&value[1]!=null){
                        message.setColorIdentityId(Long.parseLong(value[1]));
                        renderText(message);
                    }
                    paintAvatar(message,value);
                }
            });
        }
        private void renderText(MessageInfo m){
            mText.setText(AlignToPointSpan.apply(mText,renderMessage(m,this::createNickClickSpan)));
        }
        private boolean paintAvatar(MessageInfo m,String[] value){
            Trace.beginSection("TIARCA.avatar");
            try {
            MessageBuilder formats=MessageBuilder.getInstance(mText.getContext());
            String nick=m.getSender()==null?null:m.getSender().getNick();
            if(!formats.getMessageAvatars()||!m.isChatMessage()||nick==null||nick.isEmpty()){
                SimosnapAvatarLoader.clear(mAvatar,null);mAvatar.setTag(null);mAvatar.setAwayIndicatorVisible(false);return false;
            }
            mAvatar.setTag(nick);refreshAwayIndicator();
            int color=IRCColorUtils.getMessageNickColor(mText.getContext(),m);
            InitialAvatarDrawable fallback=new InitialAvatarDrawable(nick,color);
            ServerConnectionInfo connection=mFragment.getConnectionInfo();
            boolean custom=formats.getMessageCustomAvatars()&&SimosnapAvatarManager.isSupported(connection);
            String account=custom?SimosnapAvatarManager.getMessageAccount(connection,m.getSender()):null;
            boolean unknown=custom&&m.getSender().getObservedAccount()==null;
            if(account==null&&value!=null&&unknown)account=value[0];
            if(account!=null){
                SimosnapAvatarLoader.load(mAvatar,connection,account,false,fallback,null);return false;
            }
            SimosnapAvatarLoader.clear(mAvatar,null);
            mAvatar.setImageDrawable(fallback);mAvatar.setVisibility(View.VISIBLE);
            return unknown;
            } finally {Trace.endSection();}
        }

        void refreshAwayIndicator() {
            Object nick = mAvatar.getTag();
            mAvatar.setAwayIndicatorVisible(nick instanceof String && isAway((String) nick));
        }

    }

    public static class Item {
    }

    public static class MessageItem extends Item {

        MessageInfo mMessage;
        MessageId mMessageId;
        boolean mHidden;

        public MessageItem(MessageInfo message, MessageId msgId) {
            mMessage = message;
            mMessageId = msgId;
        }

    }

    public static class DayMarkerItem extends Item {

        int mDate;

        public DayMarkerItem(int date) {
            mDate = date;
        }

        public String getMessageText(Context ctx) {
            return DateUtils.formatDateTime(ctx, getDateIntMs(mDate), DateUtils.FORMAT_SHOW_DATE);
        }

    }

    public class DayMarkerHolder extends ViewHolder {

        private TextView mText;

        public DayMarkerHolder(View itemView) {
            super(itemView);
            mText = itemView.findViewById(R.id.text);
        }

        public void bind(DayMarkerItem item) {
            if (mTypeface != null)
                mText.setTypeface(mTypeface);
            if (mFontSize != -1)
                mText.setTextSize(TypedValue.COMPLEX_UNIT_SP, mFontSize);

            mText.setText(item.getMessageText(mText.getContext()));
        }

    }


    private static final Calendar sDayIntCalendar = Calendar.getInstance();
    private static final int sDaysInYear = sDayIntCalendar.getMaximum(Calendar.DAY_OF_YEAR);

    private static int getDayInt(Date date) {
        sDayIntCalendar.setTime(date);
        return sDayIntCalendar.get(Calendar.YEAR) * (sDaysInYear + 1) +
                sDayIntCalendar.get(Calendar.DAY_OF_YEAR);
    }

    private static long getDateIntMs(int date) {
        sDayIntCalendar.setTimeInMillis(0);
        sDayIntCalendar.set(Calendar.YEAR, date / (sDaysInYear + 1));
        sDayIntCalendar.set(Calendar.DAY_OF_YEAR, date % (sDaysInYear + 1));
        return sDayIntCalendar.getTimeInMillis();
    }

}
