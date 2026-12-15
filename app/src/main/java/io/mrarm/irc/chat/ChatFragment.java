package io.mrarm.irc.chat;

import android.os.Bundle;
import androidx.annotation.Nullable;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.tabs.TabLayoutMediator;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;
import androidx.core.view.GravityCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.PopupMenu;
import androidx.appcompat.widget.Toolbar;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.Date;
import java.util.List;

import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.irc.ChannelNotificationManager;
import io.mrarm.irc.DirectShareManager;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.NotificationManager;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.config.ChatSettings;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.config.UiSettingChangeCallback;

public class ChatFragment extends Fragment implements
        ServerConnectionInfo.ChannelListChangeListener,
        ServerConnectionInfo.InfoChangeListener,
        NotificationManager.UnreadMessageCountCallback {

    public static final String ARG_SERVER_UUID = "server_uuid";
    public static final String ARG_CHANNEL_NAME = "channel";
    public static final String ARG_MESSAGE_ID = "message_id";
    public static final String ARG_SEND_MESSAGE_TEXT = "message_text";

    private ServerConnectionInfo mConnectionInfo;

    private AppBarLayout mAppBar;
    private TabLayout mTabLayout;
    private ChatPagerAdapter mSectionsPagerAdapter;
    private ViewPager2 mViewPager;
    private TabLayoutMediator mTabLayoutMediator;
    private ViewPager2.OnPageChangeCallback mPageChangeCallback;
    private RecyclerView.AdapterDataObserver mPagerDataObserver;
    private ChatFragmentSendMessageHelper mSendHelper;
    private int mNormalToolbarInset;
    private OneTimeMessageJump mMessageJump;
    private String mAutoOpenChannel;
    private boolean mForceServerMenuContext;
    private boolean mChangingChannels;

    public static ChatFragment newInstance(ServerConnectionInfo server, String channel, String messageId) {
        ChatFragment fragment = new ChatFragment();
        Bundle args = new Bundle();
        args.putString(ARG_SERVER_UUID, server.getUUID().toString());
        if (channel != null)
            args.putString(ARG_CHANNEL_NAME, channel);
        if (messageId != null)
            args.putString(ARG_MESSAGE_ID, messageId);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        Bundle args = getArguments();
        mConnectionInfo = ServerConnectionManager.getInstance(requireContext())
                .getConnectionForSavedState(args == null ? null : args.getString(ARG_SERVER_UUID));
        if (mConnectionInfo == null) {
            // The Activity may still be restoring its own views. Defer navigation
            // and check that this is still the displayed fragment before replacing it.
            MainActivity activity = (MainActivity) requireActivity();
            activity.getWindow().getDecorView().post(() -> activity.recoverUnavailableChat(this));
            return null;
        }

        View rootView = inflater.inflate(R.layout.chat_fragment, container, false);
        String requestedChannel = args.getString(ARG_CHANNEL_NAME);
        String requestedMessageId = args.getString(ARG_MESSAGE_ID);

        mAppBar = rootView.findViewById(R.id.appbar);

        Toolbar toolbar = rootView.findViewById(R.id.toolbar);
        mNormalToolbarInset = toolbar.getContentInsetStartWithNavigation();

        ((AppCompatActivity) getActivity()).setSupportActionBar(toolbar);
        ((AppCompatActivity) getActivity()).getSupportActionBar().setTitle(mConnectionInfo.getName());

        ((MainActivity) getActivity()).addActionBarDrawerToggle(toolbar);
        toolbar.setOnClickListener(v -> showServerActionsFromToolbar());

        mSectionsPagerAdapter = new ChatPagerAdapter(this, mConnectionInfo, savedInstanceState);

        mViewPager = rootView.findViewById(R.id.container);
        mViewPager.setAdapter(mSectionsPagerAdapter);

        if (requestedChannel != null)
            setCurrentChannel(requestedChannel, requestedMessageId);

        mPageChangeCallback = new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int i) {
                super.onPageSelected(i);
                scheduleComposerSync();
                if (i < 0 || i >= mSectionsPagerAdapter.getItemCount())
                    return;
                String channel = mSectionsPagerAdapter.getChannel(i);
                ((MainActivity) getActivity()).getDrawerHelper().setSelectedChannel(mConnectionInfo,
                        channel);
                ((MainActivity) getActivity()).onConversationViewed(mConnectionInfo, channel);
                if (channel != null)
                    DirectShareManager.publishConversation(requireContext(), mConnectionInfo,
                            channel);
                // PVT toolbar actions depend on the selected page. Refresh them immediately
                // instead of waiting for an unrelated unread/status callback.
                ((MainActivity) getActivity()).invalidateOptionsMenu();
                ChatMessagesFragment fragment = getCurrentMessagesFragment();
                if (fragment != null)
                    fragment.updateParentCurrentChannel();
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                scheduleComposerSync();
            }
        };
        mViewPager.registerOnPageChangeCallback(mPageChangeCallback);

        mConnectionInfo.addOnChannelListChangeListener(this);
        mConnectionInfo.addOnChannelInfoChangeListener(this);

        mTabLayout = rootView.findViewById(R.id.tabs);
        mTabLayoutMediator = new TabLayoutMediator(mTabLayout, mViewPager,
                this::configureTab);
        mTabLayoutMediator.attach();

        mPagerDataObserver = new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                updateTabLayoutTabs();
            }
        };
        mSectionsPagerAdapter.registerAdapterDataObserver(mPagerDataObserver);
        mConnectionInfo.getNotificationManager().addUnreadMessageCountCallback(this);
        updateTabLayoutTabs();

        rootView.addOnLayoutChangeListener((View v, int left, int top, int right, int bottom,
                                            int oldLeft, int oldTop, int oldRight, int oldBottom) -> {
            int height = bottom - top;
            AppBarLayout appBar=mAppBar;
            appBar.post(() -> {
                if(!isAdded()||mSendHelper==null||mAppBar!=appBar||getView()!=rootView)
                    return;
                if (height < getResources().getDimensionPixelSize(R.dimen.collapse_toolbar_activate_height)) {
                    mAppBar.setVisibility(View.GONE);
                } else {
                    updateToolbarCompactLayoutStatus(height);
                    mAppBar.setVisibility(View.VISIBLE);
                }
            });
        });
        mTabLayout.addOnLayoutChangeListener((View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) -> {
            if (v!=mTabLayout||(left == oldLeft && top == oldTop && right == oldRight && bottom == oldBottom))
                return;
            mTabLayout.setScrollPosition(mTabLayout.getSelectedTabPosition(), 0.f, false);
        });

        mSendHelper = new ChatFragmentSendMessageHelper(this, rootView);
        mSendHelper.setCurrentChannel(getCurrentChannel());
        scheduleComposerSync();
        String sendText = getArguments().getString(ARG_SEND_MESSAGE_TEXT);
        if (sendText != null)
            mSendHelper.setMessageText(sendText);

        SettingsHelper.registerCallbacks(this);
        onSettingChange();

        return rootView;
    }

    @Override
    public void onDestroyView() {
        if (mSectionsPagerAdapter != null && mPagerDataObserver != null)
            mSectionsPagerAdapter.unregisterAdapterDataObserver(mPagerDataObserver);
        if (mViewPager != null && mPageChangeCallback != null)
            mViewPager.unregisterOnPageChangeCallback(mPageChangeCallback);
        if (mTabLayoutMediator != null)
            mTabLayoutMediator.detach();
        if (mSendHelper != null) {
            mSendHelper.saveDraft();
            mSendHelper = null;
        }
        if(mConnectionInfo!=null){
            mConnectionInfo.removeOnChannelListChangeListener(this);
            mConnectionInfo.removeOnChannelInfoChangeListener(this);
            mConnectionInfo.getNotificationManager().removeUnreadMessageCountCallback(this);
            SettingsHelper.unregisterCallbacks(this);
        }
        if(mViewPager!=null)mViewPager.setAdapter(null);
        super.onDestroyView();
    }

    private void updateTabLayoutTabs() {
        int count = Math.min(mSectionsPagerAdapter.getItemCount(), mTabLayout.getTabCount());
        for (int i = 0; i < count; i++)
            configureTab(mTabLayout.getTabAt(i), i);
    }

    private void configureTab(TabLayout.Tab tab, int position) {
        if (tab == null)
            return;
        tab.setText(mSectionsPagerAdapter.getPageTitle(position));
        tab.setTag(mSectionsPagerAdapter.getChannel(position));
        tab.setCustomView(R.layout.chat_tab);
        View customView = tab.getCustomView();
        if (customView == null)
            return;
        TextView textView = customView.findViewById(android.R.id.text1);
        textView.setText(mSectionsPagerAdapter.getPageTitle(position));
        textView.setTextColor(mTabLayout.getTabTextColors());
        ImageViewCompat.setImageTintList(customView.findViewById(R.id.notification_icon),
                mTabLayout.getTabTextColors());
        installTabTitleLongPress(customView, tab);
        updateTabLayoutTab(tab);
    }

    /**
     * Detects a long press without making the tab view clickable itself, so an ordinary tap
     * continues to be handled by TabLayout and changes the active conversation as before.
     */
    private void installTabTitleLongPress(View tabView, TabLayout.Tab tab) {
        final boolean[] longPressTriggered = { false };
        Runnable showMenu = () -> {
            longPressTriggered[0] = true;
            showChannelActions((String) tab.getTag());
        };
        tabView.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                longPressTriggered[0] = false;
                view.postDelayed(showMenu, ViewConfiguration.getLongPressTimeout());
                return true;
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                view.removeCallbacks(showMenu);
                if (!longPressTriggered[0])
                    tab.select();
                return true;
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                view.removeCallbacks(showMenu);
                return true;
            }
            return true;
        });
    }

    private void showServerActionsFromToolbar() {
        FragmentActivity rawActivity = getActivity();
        if (!(rawActivity instanceof MainActivity))
            return;
        MainActivity activity = (MainActivity) rawActivity;
        PopupMenu popup = new PopupMenu(activity, activity.getToolbar(), GravityCompat.END);
        activity.getMenuInflater().inflate(R.menu.menu_chat, popup.getMenu());

        // Ask MainActivity to prepare the exact same menu it would prepare on the Server tab,
        // but do it with a temporary logical server context instead of moving ViewPager2.
        mForceServerMenuContext = true;
        try {
            activity.onPrepareOptionsMenu(popup.getMenu());
        } finally {
            mForceServerMenuContext = false;
        }

        popup.setOnMenuItemClickListener(item -> {
            mForceServerMenuContext = true;
            try {
                return activity.onOptionsItemSelected(item);
            } finally {
                mForceServerMenuContext = false;
            }
        });
        popup.show();
    }

    public void showChannelActions(String channel) {
        if (mViewPager == null || mTabLayout == null)
            return;
        int position = mSectionsPagerAdapter.findExactChannel(channel);
        if (channel != null && position == 0)
            return;
        mViewPager.setCurrentItem(position);
        FragmentActivity activity = getActivity();
        if (activity instanceof MainActivity) {
            activity.invalidateOptionsMenu();
            TabLayout tabs=mTabLayout;
            tabs.post(()->{
                if(tabs==mTabLayout&&mSendHelper!=null&&getView()!=null)
                    ((MainActivity)activity).getToolbar().showOverflowMenu();
            });
        }
    }

    private void updateTabLayoutTab(TabLayout.Tab tab) {
        String channel = (String) tab.getTag();
        boolean highlight = false;
        if (channel != null) {
            ChannelNotificationManager data = mConnectionInfo.getNotificationManager().getChannelManager(channel, false);
            if (data != null)
                highlight = data.hasUnreadMessages();
        }
        tab.getCustomView().findViewById(R.id.notification_icon).setVisibility(highlight ? View.VISIBLE : View.GONE);
    }

    @UiSettingChangeCallback(keys = {
            ChatSettings.PREF_APPBAR_COMPACT_MODE,
            ChatSettings.PREF_TEXT_AUTOCORRECT_ENABLED,
            ChatSettings.PREF_FONT,
            ChatSettings.PREF_SEND_BOX_ALWAYS_MULTILINE
    })
    private void onSettingChange() {
        if(mSendHelper==null)return;
        if (getView() != null)
            updateToolbarCompactLayoutStatus(getView().getBottom() - getView().getTop());
        mSendHelper.setTabButtonVisible(true);
        mSendHelper.setMessageFieldTypeface(ChatSettings.getFont());
        mSendHelper.setAutocorrectEnabled(ChatSettings.isTextAutocorrectEnabled());
        mSendHelper.setAlwaysMultiline(ChatSettings.isSendBoxAlwaysMultiline());
    }

    public void updateToolbarCompactLayoutStatus(int height) {
        String mode = ChatSettings.getAppbarCompactMode();
        boolean enabled = mode.equals(SettingsHelper.COMPACT_MODE_ALWAYS) ||
                (mode.equals(SettingsHelper.COMPACT_MODE_AUTO) &&
                        height < getResources().getDimensionPixelSize(R.dimen.compact_toolbar_activate_height));
        setUseToolbarCompactLayout(enabled);
    }

    public void setUseToolbarCompactLayout(boolean enable) {
        Toolbar toolbar = ((MainActivity) getActivity()).getToolbar();
        if (enable == (mTabLayout.getParent() == toolbar))
            return;
        ((ViewGroup) mTabLayout.getParent()).removeView(mTabLayout);
        if (enable) {
            ViewGroup.LayoutParams params = new Toolbar.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            mTabLayout.setLayoutParams(params);
            toolbar.addView(mTabLayout);
            toolbar.setContentInsetStartWithNavigation(0);
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            mTabLayout.setLayoutParams(params);
        } else {
            mAppBar.addView(mTabLayout);
            toolbar.setContentInsetStartWithNavigation(mNormalToolbarInset);
            ViewGroup.LayoutParams params = mTabLayout.getLayoutParams();
            params.height = getResources().getDimensionPixelSize(R.dimen.chat_tabs_height);
            mTabLayout.setLayoutParams(params);
        }
    }

    public void setTabsHidden(boolean hidden) {
        mTabLayout.setVisibility(hidden ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onResume() {
        super.onResume();
        scheduleComposerSync();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        if (mSendHelper != null)
            mSendHelper.saveDraft();
        super.onSaveInstanceState(outState);
        if (mSectionsPagerAdapter != null)
            mSectionsPagerAdapter.onSaveInstanceState(outState);
    }

    public ServerConnectionInfo getConnectionInfo() {
        return mConnectionInfo;
    }

    public void setCurrentChannel(String channel, String messageId) {
        setCurrentChannel(channel, messageId, false);
    }

    public void setCurrentChannel(String channel, String messageId, boolean revealPresence) {
        boolean alreadySelected = channel != null && channel.equals(getCurrentChannel());
        if (messageId != null)
            mMessageJump = new OneTimeMessageJump(channel, messageId, revealPresence);
        int i = mSectionsPagerAdapter.findExactChannel(channel);
        mViewPager.setCurrentItem(i);
        // ViewPager does not re-create or resume a tab when it is already selected.
        // Jump directly in that case; otherwise the target tab consumes mMessageJump
        // when created or resumed.
        if (messageId != null && i > 0 && alreadySelected) {
            ChatMessagesFragment messages = getCurrentMessagesFragment();
            if (messages != null && messages.getView() != null) {
                mMessageJump = null;
                messages.jumpToMessage(messageId, revealPresence);
            }
        }
        if (i == 0) {
            // If channel was not found, cancel the notification as we most probably came here from
            // a notification.
            ChannelNotificationManager chanMgr = mConnectionInfo.getNotificationManager()
                    .getChannelManager(channel, false);
            if (chanMgr != null)
                chanMgr.cancelNotification(getActivity());
        }
    }

    OneTimeMessageJump getAndClearMessageJump(String channel) {
        if (channel != null && mMessageJump != null && channel.equals(mMessageJump.mChannel)) {
            OneTimeMessageJump ret = mMessageJump;
            mMessageJump = null;
            return ret;
        }
        return null;
    }

    public void setCurrentChannelInfo(String topic, String topicSetBy, Date topicSetOn,
                                      List<NickWithPrefix> members) {
        ((MainActivity) getActivity()).setCurrentChannelInfo(getConnectionInfo(), getCurrentChannel(),
                topic, topicSetBy, topicSetOn, members);
        if (mSendHelper != null)
            mSendHelper.setCurrentChannelMembers(members);
    }

    public String getCurrentChannel() {
        if (mForceServerMenuContext || mSectionsPagerAdapter == null || mViewPager == null)
            return null;
        int position = mViewPager.getCurrentItem();
        return position >= 0 && position < mSectionsPagerAdapter.getItemCount()
                ? mSectionsPagerAdapter.getChannel(position) : null;
    }

    /** Sending is permitted only after the actual displayed page, the selected
     * tab and the composer agree. A stale child or numeric pager index is not
     * sufficient, including during automatic PVT list changes. */
    boolean canSendTo(String composerChannel) {
        if (mChangingChannels || mForceServerMenuContext || mViewPager == null
                || mSectionsPagerAdapter == null || mTabLayout == null
                || !isResumed() || getView() == null)
            return false;
        int position = mViewPager.getCurrentItem();
        if (position < 0 || position >= mSectionsPagerAdapter.getItemCount())
            return false;
        String selected = mSectionsPagerAdapter.getChannel(position);
        TabLayout.Tab tab = mTabLayout.getTabAt(position);
        boolean tabMatches = tab != null && mTabLayout.getSelectedTabPosition() == position
                && java.util.Objects.equals(selected, tab.getTag());
        boolean pageMatches = false;
        for (Fragment child : getChildFragmentManager().getFragments()) {
            if (child instanceof ChatMessagesFragment && child.isResumed()
                    && child.getView() != null && child.getView().isShown()
                    && java.util.Objects.equals(selected,
                            ((ChatMessagesFragment) child).getChannelName())) {
                pageMatches = true;
                break;
            }
        }
        return ComposerTargetGuard.canSend(mViewPager.getScrollState() == ViewPager2.SCROLL_STATE_IDLE,
                tabMatches, pageMatches, selected, composerChannel);
    }

    void scheduleComposerSync() {
        if (mViewPager == null || mSendHelper == null)
            return;
        // Freeze both input and send until the pager and child lifecycle settle.
        mSendHelper.setTargetReady(false);
        ViewPager2 pager = mViewPager;
        pager.post(() -> {
            if (!isAdded() || getView() == null || mViewPager != pager || mSendHelper == null)
                return;
            String selected = getCurrentChannel();
            if (canSendTo(selected)) {
                mSendHelper.setCurrentChannel(selected);
                mSendHelper.setTargetReady(true);
            }
        });
    }

    /**
     * Closes the current private query and keeps focus on the immediately adjacent tab to its left.
     *
     * Capture the destination before removing the query: removing the rightmost page can make
     * ViewPager2 move left on its own, and deriving the destination afterwards would skip another
     * tab.
     */
    public void closePrivateConversationAndSelectAdjacent(String channel, String reason) {
        final int targetPosition = targetPositionAfterClose(mViewPager.getCurrentItem());
        mConnectionInfo.closePrivateConversation(channel, reason);
        ViewPager2 pager=mViewPager;
        pager.post(() -> {
            if(!isAdded()||mSendHelper==null||getView()==null||mViewPager!=pager)
                return;
            int itemCount = mSectionsPagerAdapter.getItemCount();
            if (itemCount > 0)
                mViewPager.setCurrentItem(Math.min(targetPosition, itemCount - 1), false);
        });
    }

    static int targetPositionAfterClose(int closingPosition) {
        return Math.max(0, closingPosition - 1);
    }

    private ChatMessagesFragment getCurrentMessagesFragment() {
        String channel = getCurrentChannel();
        if (channel == null)
            return null;
        for (Fragment fragment : getChildFragmentManager().getFragments()) {
            if (fragment instanceof ChatMessagesFragment &&
                    channel.equals(((ChatMessagesFragment) fragment).getChannelName()))
                return (ChatMessagesFragment) fragment;
        }
        return null;
    }

    public String getCurrentVisibleMessageId() {
        ChatMessagesFragment fragment = getCurrentMessagesFragment();
        return fragment == null ? null : fragment.getFirstVisibleMessageId();
    }

    public void markCurrentConversationRead() {
        ChatMessagesFragment fragment = getCurrentMessagesFragment();
        if (fragment != null) {
            fragment.markAsRead();
            return;
        }
        String channel = getCurrentChannel();
        if (channel != null)
            mConnectionInfo.getNotificationManager().getChannelManager(channel, true)
                    .clearUnreadMessages();
    }

    public ChatFragmentSendMessageHelper getSendMessageHelper() {
        return mSendHelper;
    }

    public void setAutoOpenChannel(String channelName) {
        mAutoOpenChannel = channelName;
        checkForAutoOpenChannel();
    }

    private void checkForAutoOpenChannel() {
        int i = mSectionsPagerAdapter.findExactChannel(mAutoOpenChannel);
        if (i != 0) {
            mViewPager.setCurrentItem(i);
            mAutoOpenChannel = null;
        }
    }

    @Override
    public void onConnectionInfoChanged(ServerConnectionInfo connection) {
        runOnUiThreadIfViewAttached(() -> {
            mSendHelper.updateVisibility();
        });
    }

    @Override
    public void onChannelListChanged(ServerConnectionInfo connection, List<String> newChannels) {
        runOnUiThreadIfViewAttached(() -> {
            String currentChannel = getCurrentChannel();
            mChangingChannels = true;
            if (mSendHelper != null) {
                mSendHelper.setTargetReady(false);
                mSendHelper.saveDraft();
            }
            try {
                mSectionsPagerAdapter.updateChannelList();
                int currentPosition = mSectionsPagerAdapter.findExactChannel(currentChannel);
                if (currentChannel != null && currentPosition == 0) {
                    int renamed = mSectionsPagerAdapter.findChannel(currentChannel);
                    // A list difference alone cannot establish that the old PVT
                    // and a new PVT are the same conversation. A real IRC rename
                    // moves the same ChannelUIData instance before publishing.
                    if (renamed > 0 && mSendHelper != null && mSendHelper.isBoundTo(
                            mConnectionInfo.getChatUIData().getChannelData(
                                    mSectionsPagerAdapter.getChannel(renamed))))
                        currentPosition = renamed;
                }
                mViewPager.setCurrentItem(currentPosition, false);
                checkForAutoOpenChannel();
            } finally {
                mChangingChannels = false;
                scheduleComposerSync();
            }
        });
    }

    @Override
    public void onUnreadMessageCountChanged(ServerConnectionInfo info, String channel,
                                            int messageCount, int oldMessageCount) {
        runOnUiThreadIfViewAttached(() -> {
            int tabNumber = mSectionsPagerAdapter.findExactChannel(channel);
            if (channel != null && tabNumber == 0)
                return;
            TabLayout.Tab tab = mTabLayout.getTabAt(tabNumber);
            if (tab != null)
                updateTabLayoutTab(tab);
            FragmentActivity activity = getActivity();
            if (activity != null)
                activity.invalidateOptionsMenu();
        });
    }

    /**
     * Connection and notification callbacks can race with {@link #onDestroyView()}.
     * Only touch the fragment UI while it is still attached to the same activity.
     */
    private void runOnUiThreadIfViewAttached(Runnable action) {
        FragmentActivity activity = getActivity();
        View view=getView();
        if(activity==null||view==null)return;
        activity.runOnUiThread(() -> {
            if(!isAdded()||getActivity()!=activity||getView()!=view||mSendHelper==null)
                return;
            action.run();
        });
    }


    static class OneTimeMessageJump {

        final String mChannel;
        final String mMessageId;
        final boolean mRevealPresence;

        private OneTimeMessageJump(String channel, String messageId, boolean revealPresence) {
            mChannel = channel;
            mMessageId = messageId;
            mRevealPresence = revealPresence;
        }

    }

}
