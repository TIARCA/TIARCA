package io.mrarm.irc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.activity.OnBackPressedCallback;
import androidx.recyclerview.widget.DividerItemDecoration;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.appcompat.widget.SearchView;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.mrarm.chatlib.dto.ChannelList;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.irc.irc.SecureListSupport;
import io.mrarm.irc.view.RecyclerViewScrollbar;
import io.mrarm.irc.view.OpaqueStatusBarRelativeLayout;
import io.mrarm.irc.util.AppExecutors;

public class ChannelListActivity extends ThemedActivity {

    public static final String ARG_SERVER_UUID = "server_uuid";
    public static final String RESULT_SELECTED_CHANNELS = "selected_channels";

    private static final String ARG_PICKER_TOKEN = "picker_token";
    private static final int ACTION_PICKER_DONE = 0x54494152;
    private static final Map<String, List<ChannelList.Entry>> sPickerEntries = new HashMap<>();

    public static final int SORT_UNSORTED = 0;
    public static final int SORT_NAME = 1;
    public static final int SORT_MEMBER_COUNT = 2;

    private ServerConnectionInfo mConnection;
    private boolean mPickerMode;
    private final Set<String> mSelectedChannels = new LinkedHashSet<>();
    private View mMainAppBar;
    private View mSearchAppBar;
    private SearchView mSearchView;
    private ListAdapter mListAdapter;
    private View mListContainer;
    private TextView mSecureListMessage;
    private ServerConnectionData mConnectionData;
    private final Handler mSecureListHandler = new Handler(Looper.getMainLooper());
    private final ServerConnectionData.ServerNoticeListener mServerNoticeListener =
            this::onServerNotice;
    private volatile boolean mSecureListBlocked;
    private long mSecureListRetryAtMillis;

    private String mFilterQuery;
    private int mSortMode = SORT_MEMBER_COUNT;

    private UpdateListTask mUpdateListTask;

    private List<ChannelList.Entry> mEntries = new ArrayList<>();
    private List<ChannelList.Entry> mFilteredEntries = Collections.emptyList();
    private volatile long mListGeneration;
    private volatile boolean mClosed;
    private final java.util.concurrent.atomic.AtomicBoolean mUpdatePosted =
            new java.util.concurrent.atomic.AtomicBoolean();

    private void scheduleListUpdate(){
        if(!mClosed&&mUpdatePosted.compareAndSet(false,true))
            mSecureListHandler.post(()->{
                mUpdatePosted.set(false);
                requestListUpdate();
            });
    }

    private final List<ChannelList.Entry> mAppendEntries = new ArrayList<>();
    private List<ChannelList.Entry> mAssignEntries = null;

    /**
     * Starts the existing channel-list screen as a local multi-select picker. The LIST data stays
     * in-process so a large network cannot exceed Android's Binder transaction size.
     */
    public static Intent getPickerIntent(Context context, List<ChannelList.Entry> entries) {
        String token = UUID.randomUUID().toString();
        synchronized (sPickerEntries) {
            sPickerEntries.put(token, new ArrayList<>(entries));
        }
        return new Intent(context, ChannelListActivity.class).putExtra(ARG_PICKER_TOKEN, token);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_channel_list);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        Toolbar searchToolbar = findViewById(R.id.search_toolbar);
        searchToolbar.setNavigationOnClickListener((View v) -> setSearchMode(false));

        mMainAppBar = findViewById(R.id.appbar);
        mSearchAppBar = findViewById(R.id.search_appbar);
        mSearchView = findViewById(R.id.search_view);
        mListContainer = findViewById(R.id.list_container);
        mSecureListMessage = findViewById(R.id.secure_list_message);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (mSearchAppBar.getVisibility() == View.VISIBLE) {
                    setSearchMode(false);
                    return;
                }
                setEnabled(false);
                try {
                    getOnBackPressedDispatcher().onBackPressed();
                } finally {
                    if (!isFinishing())
                        setEnabled(true);
                }
            }
        });

        String pickerToken = getIntent().getStringExtra(ARG_PICKER_TOKEN);
        if (pickerToken != null) {
            mPickerMode = true;
            synchronized (sPickerEntries) {
                List<ChannelList.Entry> entries = sPickerEntries.remove(pickerToken);
                if (entries != null)
                    mEntries = entries;
            }
            if (mEntries.isEmpty()) {
                Toast.makeText(this, R.string.server_channel_list_empty, Toast.LENGTH_SHORT).show();
            }
        } else {
            String uuidValue = getIntent().getStringExtra(ARG_SERVER_UUID);
            if (uuidValue == null) {
                finish();
                return;
            }
            UUID serverUUID = UUID.fromString(uuidValue);
            mConnection = ServerConnectionManager.getInstance(this).getConnection(serverUUID);
            if (mConnection == null) {
                finish();
                return;
            }
            if (mConnection.getApiInstance() instanceof ServerConnectionApi) {
                mConnectionData = ((ServerConnectionApi) mConnection.getApiInstance())
                        .getServerConnectionData();
                mConnectionData.addServerNoticeListener(mServerNoticeListener);
            }
        }

        RecyclerView recyclerView = findViewById(R.id.list);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        mListAdapter = new ListAdapter();
        recyclerView.setAdapter(mListAdapter);
        recyclerView.addItemDecoration(new DividerItemDecoration(this, DividerItemDecoration.VERTICAL));

        mSearchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                mFilterQuery = newText.toLowerCase(Locale.ROOT);
                requestListUpdate();
                return true;
            }
        });

        if (mPickerMode) {
            requestListUpdate();
        } else {
            requestServerChannelList();
        }
    }

    private void requestServerChannelList() {
        if (mConnection == null)
            return;
        mSecureListBlocked=false;
        long generation=++mListGeneration;
        mConnection.getApiInstance().listChannels(list->{
            synchronized(mAppendEntries){
                if(!acceptList(generation))return;
                mAppendEntries.clear();
                mAssignEntries=new ArrayList<>(list.getEntries());
            }
            scheduleListUpdate();
        },entry->{
            synchronized(mAppendEntries){
                if(!acceptList(generation))return;
                mAppendEntries.add(entry);
            }
            scheduleListUpdate();
        },null);
    }

    private boolean acceptList(long generation){
        return !mClosed&&!mSecureListBlocked&&generation==mListGeneration;
    }

    private void onServerNotice(String text) {
        if (mSecureListBlocked || mConnectionData == null ||
                !SecureListSupport.isBlockingNotice(text))
            return;
        int waitSeconds = mConnectionData.getSupportList().getSecureListWaitSeconds();
        if (waitSeconds < 0)
            return;
        mSecureListBlocked=true;
        runOnUiThread(()->{
            if(!mClosed&&!isFinishing())showSecureListBlocked(waitSeconds);
        });
    }

    private void showSecureListBlocked(int waitSeconds) {
        synchronized (mAppendEntries) {
            mAppendEntries.clear();
            mAssignEntries=null;
            mEntries=new ArrayList<>();
        }
        mFilteredEntries=Collections.emptyList();
        if (mListAdapter != null)
            mListAdapter.notifyDataSetChanged();
        if (mListContainer != null)
            mListContainer.setVisibility(View.GONE);
        if (mSecureListMessage == null)
            return;
        mSecureListMessage.setVisibility(View.VISIBLE);
        mSecureListHandler.removeCallbacks(mSecureListCountdown);
        if (waitSeconds == 0) {
            mSecureListRetryAtMillis = -1L;
            mSecureListMessage.setText(R.string.channel_list_secure_auth_required);
            return;
        }
        long now = System.currentTimeMillis();
        mSecureListRetryAtMillis = SecureListSupport.getRetryAtMillis(waitSeconds,
                mConnectionData.getRegistrationTimeMillis(), now);
        updateSecureListCountdown();
    }

    private final Runnable mSecureListCountdown = this::updateSecureListCountdown;

    private void updateSecureListCountdown() {
        if (mSecureListRetryAtMillis <= 0L || isFinishing() || isDestroyed())
            return;
        int remaining = SecureListSupport.getRemainingSeconds(
                mSecureListRetryAtMillis, System.currentTimeMillis());
        if (remaining <= 0) {
            hideSecureListMessage();
            requestServerChannelList();
            return;
        }
        mSecureListMessage.setText(getResources().getQuantityString(
                R.plurals.channel_list_secure_wait, remaining, remaining));
        mSecureListHandler.postDelayed(mSecureListCountdown, 1000L);
    }

    private void hideSecureListMessage() {
        mSecureListHandler.removeCallbacks(mSecureListCountdown);
        mSecureListRetryAtMillis = -1L;
        if (mSecureListMessage != null)
            mSecureListMessage.setVisibility(View.GONE);
        if (mListContainer != null)
            mListContainer.setVisibility(View.VISIBLE);
    }

    @Override
    protected void onDestroy() {
        mClosed=true;
        mSecureListHandler.removeCallbacksAndMessages(null);
        if (mConnectionData != null)
            mConnectionData.removeServerNoticeListener(mServerNoticeListener);
        super.onDestroy();
    }

    static boolean sameQuery(String previous,int previousSort,String current,int currentSort){
        return previousSort==currentSort&&java.util.Objects.equals(previous,current);
    }

    private static boolean filterEntry(ChannelList.Entry entry, String query) {
        return query == null || query.length() == 0 ||
                entry.getChannel().toLowerCase(Locale.ROOT).contains(query);
    }

    static List<ChannelList.Entry> filterAndSort(List<ChannelList.Entry> entries,String query,int sort){
        List<ChannelList.Entry> result=new ArrayList<>();
        for(ChannelList.Entry entry:entries)
            if(filterEntry(entry,query))result.add(entry);
        if(sort==SORT_NAME)
            result.sort((l,r)->l.getChannel().compareToIgnoreCase(r.getChannel()));
        else if(sort==SORT_MEMBER_COUNT)
            result.sort((l,r)->Integer.compare(r.getMemberCount(),l.getMemberCount()));
        return result;
    }

    private void requestListUpdate() {
        if (!mClosed&&!isFinishing()&&!mSecureListBlocked&&mUpdateListTask == null) {
            mUpdateListTask = new UpdateListTask(this);
            AppExecutors.IO.execute(mUpdateListTask);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_channel_list, menu);
        if (mPickerMode) {
            menu.add(Menu.NONE, ACTION_PICKER_DONE, Menu.NONE, R.string.action_done)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == ACTION_PICKER_DONE) {
            Intent result = new Intent();
            result.putStringArrayListExtra(RESULT_SELECTED_CHANNELS,
                    new ArrayList<>(mSelectedChannels));
            setResult(Activity.RESULT_OK, result);
            finish();
            return true;
        } else if (id == android.R.id.home) {
            InputMethodManager manager = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            manager.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), InputMethodManager.HIDE_NOT_ALWAYS);
            finish();
            return true;
        } else if (id == R.id.action_search) {
            setSearchMode(true);
            mSearchView.setIconified(false);
            return true;
        } else if (id == R.id.action_sort_none || id == R.id.action_sort_name || id == R.id.action_sort_member_count) {
            if (id == R.id.action_sort_name)
                mSortMode = SORT_NAME;
            else if (id == R.id.action_sort_member_count)
                mSortMode = SORT_MEMBER_COUNT;
            else
                mSortMode = SORT_UNSORTED;
            requestListUpdate();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    public void setSearchMode(boolean searchMode) {
        mMainAppBar.setVisibility(searchMode ? View.GONE : View.VISIBLE);
        mSearchAppBar.setVisibility(searchMode ? View.VISIBLE : View.GONE);

        int statusColor = ContextCompat.getColor(this, searchMode ?
                R.color.searchColorPrimaryDark : R.color.colorPrimaryDark);
        ((OpaqueStatusBarRelativeLayout) findViewById(R.id.main_content))
                .setInsetColor(statusColor);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(searchMode);
        if (!searchMode) {
            mFilterQuery = null;
            mSearchView.setQuery(null, false);
            requestListUpdate();
        }
    }

    public class ListAdapter extends RecyclerView.Adapter<ListEntry>
            implements RecyclerViewScrollbar.LetterAdapter {

        @Override
        public ListEntry onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.channel_list_item, parent, false);
            return new ListEntry(view);
        }

        @Override
        public void onBindViewHolder(ListEntry holder, int position) {
            holder.bind(mFilteredEntries.get(position));
        }

        @Override
        public String getLetterFor(int position) {
            if (mSortMode != SORT_NAME)
                return null;
            String channel=mFilteredEntries.get(position).getChannel();
            return channel.length() >= 2 ? channel.substring(1, 2).toUpperCase(Locale.ROOT) : "?";
        }

        @Override
        public int getItemCount() {
            return mFilteredEntries.size();
        }
    }

    public class ListEntry extends RecyclerView.ViewHolder {

        private final TextView mName;
        private final TextView mTopic;

        public ListEntry(View itemView) {
            super(itemView);
            mName = itemView.findViewById(R.id.name);
            mTopic = itemView.findViewById(R.id.topic);
            itemView.setOnClickListener((View view) -> {
                String channel = (String) mName.getTag();
                if (mPickerMode) {
                    if (mSelectedChannels.contains(channel))
                        mSelectedChannels.remove(channel);
                    else
                        mSelectedChannels.add(channel);
                    int position = getBindingAdapterPosition();
                    if (position != RecyclerView.NO_POSITION)
                        mListAdapter.notifyItemChanged(position);
                    return;
                }

                List<String> channels = new ArrayList<>();
                channels.add(channel);
                mConnection.getApiInstance().joinChannels(channels, (Void v) -> {
                    runOnUiThread(() -> {
                        if(mClosed||isFinishing())return;
                        finish();
                        startActivity(MainActivity.getLaunchIntent(ChannelListActivity.this,
                                mConnection, channels.get(0)));
                    });
                }, null);
            });
        }

        public void bind(ChannelList.Entry entry) {
            String title = mName.getResources().getQuantityString(
                    R.plurals.channel_list_title_with_member_count, entry.getMemberCount(),
                    entry.getChannel(), entry.getMemberCount());
            if (mPickerMode && mSelectedChannels.contains(entry.getChannel()))
                title = "✓ " + title;
            mName.setText(title);
            mName.setTag(entry.getChannel());
            mTopic.setText(entry.getTopic().trim());
            mTopic.setVisibility(mTopic.getText().length() > 0 ? View.VISIBLE : View.GONE);
        }
    }

    private static class UpdateListTask implements Runnable {

        private final WeakReference<ChannelListActivity> mActivity;
        private final String mStartFilterQuery;
        private final int mStartSortMode;
        private final long generation;

        public UpdateListTask(ChannelListActivity activity) {
            mActivity = new WeakReference<>(activity);
            mStartFilterQuery = activity.mFilterQuery;
            mStartSortMode=activity.mSortMode;
            generation=activity.mListGeneration;
        }

        private List<ChannelList.Entry> buildFilteredList() {
            ChannelListActivity activity = mActivity.get();
            if (activity == null)
                return null;
            List<ChannelList.Entry> entries;
            synchronized(activity.mAppendEntries){
                if(!activity.acceptList(generation))return Collections.emptyList();
                if(activity.mAssignEntries!=null){
                    activity.mEntries=activity.mAssignEntries;
                    activity.mAssignEntries=null;
                }
                activity.mEntries.addAll(activity.mAppendEntries);
                activity.mAppendEntries.clear();
                entries=activity.mEntries;
            }
            return filterAndSort(entries,mStartFilterQuery,mStartSortMode);
        }

        @Override
        public void run() {
            List<ChannelList.Entry> ret = buildFilteredList();
            ChannelListActivity activity = mActivity.get();
            if (activity == null || ret == null || activity.isFinishing() || activity.isDestroyed())
                return;
            activity.runOnUiThread(() -> deliverResult(ret));
        }

        private void deliverResult(List<ChannelList.Entry> ret) {
            ChannelListActivity activity = mActivity.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed())
                return;
            activity.mUpdateListTask=null;
            if(activity.acceptList(generation)&&sameQuery(mStartFilterQuery,mStartSortMode,
                    activity.mFilterQuery,activity.mSortMode)){
                activity.mFilteredEntries=ret;
                activity.mListAdapter.notifyDataSetChanged();
                synchronized(activity.mAppendEntries){
                    if(activity.mAppendEntries.isEmpty()&&activity.mAssignEntries==null)return;
                }
            }
            activity.requestListUpdate();
        }
    }
}
