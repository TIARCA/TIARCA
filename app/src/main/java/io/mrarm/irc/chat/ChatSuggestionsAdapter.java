package io.mrarm.irc.chat;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Filter;
import android.widget.Filterable;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;

import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.dialog.NicknameContextMenu;
import io.mrarm.irc.util.SelectableRecyclerViewAdapter;

public class ChatSuggestionsAdapter extends SelectableRecyclerViewAdapter<ChatSuggestionsAdapter.ItemHolder> implements Filterable {

    private ServerConnectionInfo mConnection;
    private List<NickWithPrefix> mMembers;
    private List<Object> mFilteredItems;
    private boolean mMembersEnabled = false;
    private boolean mChannelsEnabled = false;
    private boolean mUsersEnabled = false;
    private boolean mServicesEnabled = false;
    private MyFilter mFilter;
    private OnItemClickListener mClickListener;
    // Keep the completed nickname actionable until the user edits or dismisses the popup.
    private NickWithPrefix mPinnedNickname;

    public ChatSuggestionsAdapter(Context context, ServerConnectionInfo connection, List<NickWithPrefix> members) {
        super(context);
        mConnection = connection;
        mMembers = members;
        mFilteredItems = null;
    }

    public void setClickListener(OnItemClickListener listener) {
        mClickListener = listener;
    }

    public void setMembers(List<NickWithPrefix> members) {
        mMembers = members;
    }

    public void setEnabledSuggestions(boolean members, boolean channels, boolean users) {
        synchronized (this) {
            mMembersEnabled = members;
            mChannelsEnabled = channels;
            mUsersEnabled = users;
        }
    }

    public void setServiceSuggestionsEnabled(boolean enabled) {
        synchronized (this) {
            mServicesEnabled = enabled;
        }
    }

    public boolean areMembersEnabled() {
        synchronized (this) {
            return mMembersEnabled;
        }
    }

    public boolean areChannelsEnabled() {
        synchronized (this) {
            return mChannelsEnabled;
        }
    }

    public boolean areUsersEnabled() {
        synchronized (this) {
            return mUsersEnabled;
        }
    }

    public void pinNickname(NickWithPrefix nickname) {
        mPinnedNickname = nickname;
        notifyDataSetChanged();
    }

    public void clearPinnedNickname() {
        if (mPinnedNickname != null) {
            mPinnedNickname = null;
            notifyDataSetChanged();
        }
    }

    public boolean hasPinnedNickname() {
        return mPinnedNickname != null;
    }

    public boolean isPinnedNickname(Object item) {
        return mPinnedNickname != null && mPinnedNickname == item;
    }

    public Object getItem(int position) {
        if (mPinnedNickname != null) {
            if (position != 0)
                throw new IndexOutOfBoundsException();
            return mPinnedNickname;
        }
        return mFilteredItems.get(position);
    }

    @Override
    public ItemHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.chat_member, parent, false);
        return new ItemHolder(view);
    }

    @Override
    public void onBindViewHolder(ItemHolder holder, int position) {
        super.onBindViewHolder(holder, position);
        holder.bind(getItem(position));
    }

    @Override
    public int getItemCount() {
        return mPinnedNickname != null ? 1 : (mFilteredItems == null ? 0 : mFilteredItems.size());
    }

    @Override
    public Filter getFilter() {
        if (mFilter == null)
            mFilter = new MyFilter();
        return mFilter;
    }

    private boolean showNickContextMenu(View view, NickWithPrefix nick) {
        Context context = view.getContext();
        String sourceChannel = null;
        if (context instanceof MainActivity) {
            Fragment fragment = ((MainActivity) context).getCurrentFragment();
            if (fragment instanceof ChatFragment &&
                    ((ChatFragment) fragment).getConnectionInfo() == mConnection)
                sourceChannel = ((ChatFragment) fragment).getCurrentChannel();
        }
        NicknameContextMenu.show(context, mConnection, nick.getNick(), sourceChannel);
        return true;
    }

    public class ItemHolder extends SelectableRecyclerViewAdapter.ViewHolder {

        private TextView mText;

        public ItemHolder(View view) {
            super(view);
            mText = view.findViewById(R.id.chat_member);
            view.setOnClickListener((View v) -> {
                mClickListener.onItemClick(v.getTag());
            });
            view.setOnLongClickListener((View v) -> {
                Object item = v.getTag();
                return item instanceof NickWithPrefix &&
                        showNickContextMenu(v, (NickWithPrefix) item);
            });
        }

        public void bind(Object item) {
            itemView.setTag(item);
            if (item instanceof NickWithPrefix) {
                ChannelInfoAdapter.MemberHolder.bindText(mText, (NickWithPrefix) item);
            } else {
                mText.setText(item.toString());
                mText.setTextColor(ContextCompat.getColor(mText.getContext(), R.color.memberNormal));
            }
        }

    }

    static void addUniqueUsers(List<Object> list, Set<String> added, Iterable<String> users,
                               IRCCaseMapping mapping) {
        for (String user : users) {
            if (user != null && added.add(mapping.fold(user)))
                list.add(user);
        }
    }

    private class MyFilter extends Filter {

        @Override
        protected FilterResults performFiltering(CharSequence constraint) {
            FilterResults ret = new FilterResults();
            String str = constraint == null ? "" : constraint.toString().toLowerCase(Locale.ROOT);
            String mstr = str;
            if (str.length() > 0 && str.charAt(0) == '@')
                mstr = str.substring(1);
            List<Object> list = new ArrayList<>();
            Set<String> added = new HashSet<>();
            IRCCaseMapping mapping = mConnection.getApiInstance() instanceof ServerConnectionApi
                    ? ((ServerConnectionApi) mConnection.getApiInstance()).getServerConnectionData()
                            .getSupportList().getCaseMapping()
                    : IRCCaseMapping.RFC1459;
            if (areMembersEnabled() && mMembers != null) {
                for (NickWithPrefix member : mMembers) {
                    if (member.getNick().regionMatches(true, 0, mstr, 0, mstr.length()) &&
                            added.add(mapping.fold(member.getNick())))
                        list.add(member);
                }
            }
            if (mServicesEnabled) {
                for (String service : mConnection.getServiceNicks()) {
                    if (service.regionMatches(true, 0, mstr, 0, mstr.length()) &&
                            added.add(mapping.fold(service)))
                        list.add(service);
                }
            }
            if (areChannelsEnabled()) {
                ModeList channelTypes = ((ServerConnectionApi) mConnection.getApiInstance())
                        .getServerConnectionData().getSupportList().getSupportedChannelTypes();
                for (String channel : mConnection.getChannels()) {
                    if (channel.length() == 0 || !channelTypes.contains(channel.charAt(0)))
                        continue;
                    if (channel.regionMatches(true, 0, str, 0, str.length()))
                        list.add(channel);
                }
            }
            if (areUsersEnabled()) {
                try {
                    addUniqueUsers(list, added,
                            mConnection.getApiInstance().getUserInfoApi().findUsers(str, null, null).get(),
                            mapping);
                } catch (Exception ignored) {
                }
            }
            ret.values = list;
            ret.count = list.size();
            return ret;
        }

        @Override
        @SuppressWarnings("unchecked")
        protected void publishResults(CharSequence constraint, FilterResults results) {
            mFilteredItems = (List<Object>) results.values;
            notifyDataSetChanged();
        }

    }

    public interface OnItemClickListener {
        void onItemClick(Object item);
    }

}
