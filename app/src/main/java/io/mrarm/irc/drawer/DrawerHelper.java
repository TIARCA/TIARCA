package io.mrarm.irc.drawer;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Resources;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.view.View;

import java.util.List;

import androidx.fragment.app.Fragment;

import io.mrarm.irc.MainActivity;
import io.mrarm.irc.GuideActivity;
import io.mrarm.irc.MonitoredServersActivity;
import io.mrarm.irc.MonitoredUsersActivity;
import io.mrarm.irc.NotificationManager;
import io.mrarm.irc.chat.ChatFragment;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.SettingsActivity;
import io.mrarm.irc.view.LockableDrawerLayout;

public class DrawerHelper implements ServerConnectionManager.ConnectionsListener,
        ServerConnectionInfo.InfoChangeListener, ServerConnectionInfo.ChannelListChangeListener,
        NotificationManager.UnreadMessageCountCallback {

    private Activity mActivity;
    private LockableDrawerLayout mDrawerLayout;
    private RecyclerView mRecyclerView;
    private LinearLayoutManager mLayoutManager;
    private DrawerMenuListAdapter mAdapter;
    private DrawerMenuItem mManageServersItem;
    private DrawerMenuItem mSettingsItem;
    private boolean mHasRegisteredListeners, unreadDirty;

    public DrawerHelper(Activity activity) {
        mActivity = activity;
        mDrawerLayout = activity.findViewById(R.id.drawer_layout);
        mRecyclerView = activity.findViewById(R.id.nav_list);
        mLayoutManager = new LinearLayoutManager(activity);
        mRecyclerView.setLayoutManager(mLayoutManager);

        Resources r = activity.getResources();

        mAdapter = new DrawerMenuListAdapter(activity, mDrawerLayout);

        DrawerMenuItem monitoredUsersItem = new DrawerMenuItem(r.getString(R.string.title_activity_monitored_users),
                R.drawable.ic_user);
        monitoredUsersItem.setOnClickListener(view -> {
            ServerConnectionInfo currentConnection = null;
            if (activity instanceof MainActivity) {
                Fragment current = ((MainActivity) activity).getCurrentFragment();
                if (current instanceof ChatFragment) {
                    currentConnection = ((ChatFragment) current).getConnectionInfo();
                }
            }
            MonitoredUsersActivity.open(activity, currentConnection);
            mDrawerLayout.closeDrawers();
        });
        mAdapter.addTopMenuItem(monitoredUsersItem);
        mManageServersItem = new DrawerMenuItem(r.getString(R.string.action_servers), R.drawable.ic_edit);
        mAdapter.addMenuItem(mManageServersItem);
        mSettingsItem = new DrawerMenuItem(r.getString(R.string.action_settings), R.drawable.ic_settings);
        mSettingsItem.setOnClickListener((View view) -> {
            activity.startActivity(new Intent(activity, SettingsActivity.class));
        });
        mAdapter.addMenuItem(mSettingsItem);
        DrawerMenuItem guideItem = new DrawerMenuItem(r.getString(R.string.guide_title),
                R.drawable.ic_info);
        guideItem.setOnClickListener(view -> {
            mDrawerLayout.closeDrawers();
            if (activity instanceof MainActivity)
                ((MainActivity) activity).openGuide();
            else
                activity.startActivity(new Intent(activity, GuideActivity.class));
        });
        mAdapter.addMenuItem(guideItem);

        mDrawerLayout.addDrawerListener(new DrawerLayout.DrawerListener() {
            boolean wasClosed = false;

            @Override
            public void onDrawerSlide(View drawerView, float slideOffset) {
                if(unreadDirty&&mDrawerLayout.isDrawerVisible(GravityCompat.START)){
                    unreadDirty=false;mAdapter.notifyDataSetChanged();
                }
            }

            @Override
            public void onDrawerOpened(View drawerView) {
                wasClosed = false;
            }

            @Override
            public void onDrawerClosed(View drawerView) {
                wasClosed = true;
            }

            @Override
            public void onDrawerStateChanged(int newState) {
                if (newState == DrawerLayout.STATE_DRAGGING && wasClosed) {
                    updateScrollPosition();
                    wasClosed = false;
                }
            }
        });
        mRecyclerView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            int oldPadding;
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (oldLeft == left && oldTop == top && oldRight == right && oldBottom == bottom && mRecyclerView.getPaddingBottom() == oldPadding)
                    return;
                oldPadding = mRecyclerView.getPaddingBottom();
                if (mDrawerLayout.isDrawerVisible(GravityCompat.START))
                    updateScrollPosition();
            }
        });
        mRecyclerView.setAdapter(mAdapter);
    }

    public void registerListeners() {
        if (mHasRegisteredListeners)
            return;
        ServerConnectionManager.getInstance(mActivity).addListener(this);
        ServerConnectionManager.getInstance(mActivity).addGlobalConnectionInfoListener(this);
        ServerConnectionManager.getInstance(mActivity).addGlobalChannelListListener(this);
        NotificationManager.getInstance().addGlobalUnreadMessageCountCallback(this);
        mHasRegisteredListeners = true;
    }

    public void unregisterListeners() {
        if (!mHasRegisteredListeners)
            return;
        ServerConnectionManager.getInstance(mActivity).removeListener(this);
        ServerConnectionManager.getInstance(mActivity).removeGlobalConnectionInfoListener(this);
        ServerConnectionManager.getInstance(mActivity).removeGlobalChannelListListener(this);
        NotificationManager.getInstance().removeGlobalUnreadMessageCountCallback(this);
        mHasRegisteredListeners = false;
    }

    public void setChannelClickListener(DrawerMenuListAdapter.ChannelClickListener listener) {
        mAdapter.setChannelClickListener(listener);
    }

    public void setChannelLongClickListener(DrawerMenuListAdapter.ChannelLongClickListener listener) {
        mAdapter.setChannelLongClickListener(listener);
    }

    public DrawerMenuItem getManageServersItem() {
        return mManageServersItem;
    }

    public void setSelectedChannel(ServerConnectionInfo server, String channel) {
        mAdapter.setSelectedChannel(server, channel);
    }

    public void setSelectedMenuItem(DrawerMenuItem menuItem) {
        mAdapter.setSelectedMenuItem(menuItem);
    }

    private void updateScrollPosition() {
        int pos = mAdapter.getSelectedItemIndex();
        if (pos == -1)
            return;
        int s = mLayoutManager.findFirstCompletelyVisibleItemPosition();
        int e = mLayoutManager.findLastCompletelyVisibleItemPosition();
        if (pos < s || pos > e) {
            mLayoutManager.scrollToPositionWithOffset(pos, (mLayoutManager.getHeight()
                    - mLayoutManager.getPaddingTop() - mLayoutManager.getPaddingBottom()) / 3);
        }
    }

    @Override
    public void onConnectionAdded(ServerConnectionInfo connection) {
        mActivity.runOnUiThread(mAdapter::notifyServerListChanged);
    }

    @Override
    public void onConnectionRemoved(ServerConnectionInfo connection) {
        mActivity.runOnUiThread(mAdapter::notifyServerListChanged);
    }

    @Override
    public void onConnectionOrderChanged() {
        mActivity.runOnUiThread(mAdapter::notifyServerListChanged);
    }

    @Override
    public void onConnectionInfoChanged(ServerConnectionInfo connection) {
        mActivity.runOnUiThread(() -> {
            mAdapter.notifyServerInfoChanged(connection);
        });
    }

    @Override
    public void onChannelListChanged(ServerConnectionInfo connection, List<String> newChannels) {
        mActivity.runOnUiThread(mAdapter::notifyServerListChanged);
    }

    @Override
    public void onUnreadMessageCountChanged(ServerConnectionInfo info, String channel,
                                            int messageCount, int oldMessageCount) {
        mActivity.runOnUiThread(() -> {
            if(mDrawerLayout.isDrawerVisible(GravityCompat.START))
                mAdapter.notifyChannelUnreadCountChanged(info,channel);
            else unreadDirty=true;
        });
    }

}
