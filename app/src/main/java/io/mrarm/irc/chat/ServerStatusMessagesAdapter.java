package io.mrarm.irc.chat;

import android.app.Dialog;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.RecyclerView;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.dto.StatusMessageList;
import io.mrarm.chatlib.dto.WhoisStatusMessageInfo;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.dialog.UserBottomSheetDialog;
import io.mrarm.irc.dialog.NicknameContextMenu;
import io.mrarm.irc.dialog.MenuBottomSheetDialog;
import io.mrarm.irc.lua.MaskFinderManager;
import io.mrarm.irc.lua.LuaAutoModReport;
import io.mrarm.irc.lua.MaskFinderStatusMessageInfo;
import io.mrarm.irc.irc.CallerIdAcceptManager;
import io.mrarm.irc.irc.CallerIdStatusMessageInfo;
import io.mrarm.irc.irc.WhowasStatusMessageInfo;
import io.mrarm.irc.view.WhowasRecordView;
import io.mrarm.irc.util.AlignToPointSpan;
import io.mrarm.irc.util.IRCColorUtils;
import io.mrarm.irc.util.MessageBuilder;
import io.mrarm.irc.util.SelectableLinkMovementMethod;
import io.mrarm.irc.util.LongClickableSpan;

public class ServerStatusMessagesAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int TYPE_MESSAGE = 0;
    private static final int TYPE_EXPANDABLE_MESSAGE = 1;
    private static final int TYPE_WHOWAS = 2;
    private static final Pattern ACCEPT_LIST_CONFIRMATION = Pattern.compile(
            "^([^\\s:]+)\\s+is now on your accept list(?:\\.|$)", Pattern.CASE_INSENSITIVE);

    private ServerConnectionInfo mConnection;
    private StatusMessageList mMessages;
    private Set<StatusMessageInfo> mExpandedMessages;
    private Typeface mTypeface;
    private int mFontSize;

    public ServerStatusMessagesAdapter(ServerConnectionInfo connection,
                                       StatusMessageList messages) {
        mConnection = connection;
        setMessages(messages);
    }

    public void setMessageFont(Typeface typeface, int textSize) {
        mTypeface = typeface;
        mFontSize = textSize;
    }

    public void setMessages(StatusMessageList messages) {
        this.mMessages = messages;
        mExpandedMessages = new HashSet<>();
        notifyDataSetChanged();
    }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup viewGroup, int viewType) {
        if (viewType == TYPE_MESSAGE) {
            View view = LayoutInflater.from(viewGroup.getContext())
                    .inflate(R.layout.chat_message, viewGroup, false);
            return new MessageHolder(view);
        } else if (viewType == TYPE_EXPANDABLE_MESSAGE) {
            View view = LayoutInflater.from(viewGroup.getContext())
                    .inflate(R.layout.chat_expandable_message, viewGroup, false);
            return new ExpandableMessageHolder(view, this);
        } else if (viewType == TYPE_WHOWAS) {
            return new WhowasHolder(new WhowasRecordView(viewGroup.getContext()));
        }
        return null;
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        int viewType = holder.getItemViewType();
        if (viewType == TYPE_MESSAGE) {
            ((MessageHolder) holder).bind(mMessages.getMessages().get(position));
        } else if (viewType == TYPE_EXPANDABLE_MESSAGE) {
            ((ExpandableMessageHolder) holder).bind(mMessages.getMessages().get(position));
        } else if (viewType == TYPE_WHOWAS) {
            ((WhowasHolder) holder).bind((WhowasStatusMessageInfo)
                    mMessages.getMessages().get(position));
        }
    }

    /** Append a live event and discard expansion state for evicted rows. */
    void appendLiveMessage(StatusMessageInfo message, int limit) {
        java.util.List<StatusMessageInfo> rows = mMessages.getMessages();
        int oldSize = rows.size();
        rows.add(message);
        int removed = Math.max(0, rows.size() - limit);
        if (removed > 0) {
            for (int i = 0; i < removed; i++)
                mExpandedMessages.remove(rows.get(i));
            rows.subList(0, removed).clear();
            notifyItemRangeRemoved(0, removed);
        }
        notifyItemInserted(oldSize - removed);
    }

    boolean isExpanded(StatusMessageInfo message) {
        return mExpandedMessages.contains(message);
    }

    void toggleExpandItem(int position) {
        StatusMessageInfo info = mMessages.getMessages().get(position);
        if (mExpandedMessages.contains(info))
            mExpandedMessages.remove(info);
        else
            mExpandedMessages.add(info);
        notifyItemChanged(position);
    }

    @Override
    public int getItemCount() {
        return mMessages.getMessages().size();
    }

    @Override
    public int getItemViewType(int position) {
        if (mMessages.getMessages().get(position) instanceof WhowasStatusMessageInfo)
            return TYPE_WHOWAS;
        StatusMessageInfo.MessageType type = mMessages.getMessages().get(position).getType();
        if (type == StatusMessageInfo.MessageType.MOTD ||
                type == StatusMessageInfo.MessageType.WHOIS)
            return TYPE_EXPANDABLE_MESSAGE;
        return TYPE_MESSAGE;
    }

    public class WhowasHolder extends RecyclerView.ViewHolder {
        private final WhowasRecordView recordView;
        WhowasHolder(WhowasRecordView view) {
            super(view);
            recordView = view;
        }
        void bind(WhowasStatusMessageInfo info) {
            recordView.bind(mConnection, info.getResult(), info.getDate());
        }
    }

    public class MessageHolder extends RecyclerView.ViewHolder {

        private TextView mText;
        private final int originalBottomPadding;

        public MessageHolder(View v) {
            super(v);
            mText = v.findViewById(R.id.chat_message);
            originalBottomPadding = mText.getPaddingBottom();
            configureSelectableText(mText);
            v.setOnLongClickListener(view -> {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION)
                    return false;
                StatusMessageInfo message = mMessages.getMessages().get(position);
                if (!mConnection.isKnownServiceNick(message.getSender()))
                    return false;
                showServiceMessageMenu(view, message);
                return true;
            });
        }

        public void bind(StatusMessageInfo message) {
            if (mTypeface != null)
                mText.setTypeface(mTypeface);
            if (mFontSize != -1)
                mText.setTextSize(TypedValue.COMPLEX_UNIT_SP, mFontSize);

            Context context = mText.getContext();
            boolean autoMod = message instanceof LuaAutoModReport.Notice;
            mText.setPadding(mText.getPaddingLeft(), mText.getPaddingTop(), mText.getPaddingRight(),
                    originalBottomPadding + (autoMod ? Math.round(4 * mText.getResources().getDisplayMetrics().density) : 0));
            if (autoMod) {
                mText.setText(buildAutoModMessage(mText, (LuaAutoModReport.Notice) message));
                return;
            }
            if (message.getType() == StatusMessageInfo.MessageType.DISCONNECT_WARNING) {
                mText.setText(AlignToPointSpan.apply(mText, MessageBuilder.getInstance(context)
                        .buildServerDisconnectWarning(message.getDate())));
                return;
            }
            if (message instanceof CallerIdStatusMessageInfo) {
                mText.setText(AlignToPointSpan.apply(mText,
                        buildCallerIdMessage(context, (CallerIdStatusMessageInfo) message)));
                return;
            }
            boolean acceptConfirmation = CallerIdAcceptManager.isAcceptServerNotice(
                    message.getMessage());
            if (acceptConfirmation && context instanceof MainActivity)
                ((MainActivity) context).invalidateOptionsMenu();
            CharSequence built = MessageBuilder.getInstance(context).buildStatusMessage(message,
                    createServiceClickSpan(message));
            built = addAcceptConfirmationNickLink(built, message.getMessage());
            if (message instanceof MaskFinderStatusMessageInfo)
                built = decorateMaskFinder(built, (MaskFinderStatusMessageInfo) message,
                        context);
            mText.setText(AlignToPointSpan.apply(mText, built));
        }

    }

    private CharSequence buildAutoModMessage(TextView view, LuaAutoModReport.Notice info) {
        Context context = view.getContext();
        // Derive contrast from the actual message text color, including light themes.
        boolean dark = ColorUtils.calculateLuminance(view.getCurrentTextColor()) > 0.5;
        int teal = dark ? 0xff65c8c0 : 0xff006a62;
        int pink = dark ? 0xffe98ab0 : 0xff9b245d;
        int blue = dark ? 0xff85bcff : 0xff145ca8;
        int muted = dark ? 0xffb5b5b5 : 0xff565656;
        int status = info.isMonitor() ? (dark ? 0xffe5b85c : 0xff805500) :
                info.isWarning() ? (dark ? 0xffefa45b : 0xff984600) :
                        (dark ? 0xffff8383 : 0xffb11e28);
        int green = dark ? 0xff82cf90 : 0xff246c35;

        SpannableStringBuilder text = new SpannableStringBuilder(
                MessageBuilder.getInstance(context).createServerTimestamp(info.getDate()));
        text.append(" ");
        int start = text.length();
        text.append("AutoMod (").append(info.engine).append(")");
        tint(text, start, teal);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append("  ");
        start = text.length();
        text.append(info.channel);
        tint(text, start, pink);
        text.append("\n");
        appendAutoModNick(text, info, info.nick, blue);
        for (String alias : info.aliases) {
            if (alias.equalsIgnoreCase(info.nick)) continue;
            text.append(" / ");
            appendAutoModNick(text, info, alias, blue);
        }
        text.append("\n");
        start = text.length();
        if (info.level > 0) text.append("Infrazione ").append(Integer.toString(info.level)).append(" - ");
        text.append(info.actionText());
        if (info.isMonitor() && "B2".equals(info.engine))
            text.append(" · ").append(info.explanation);
        tint(text, start, status);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!info.isMonitor() || !"B2".equals(info.engine)) {
            text.append("\n");
            start = text.length();
            text.append(info.explanation);
            tint(text, start, muted);
        }
        if (info.original != null) {
            text.append("\n");
            start = text.length();
            text.append(info.original);
            if (start < text.length())
                text.setSpan(new StyleSpan(Typeface.ITALIC), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        String sent = info.sentText();
        if (!sent.isEmpty()) {
            text.append("\n");
            start = text.length();
            text.append("✓ Scritto su IRC (non confermato): ").append(sent);
            tint(text, start, green);
            text.setSpan(new RelativeSizeSpan(0.85f), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        String failure=info.failureText();
        if(!failure.isEmpty()) {
            text.append("\n");
            start=text.length();
            text.append(failure);
            tint(text,start,dark?0xffff8383:0xffb11e28);
            text.setSpan(new RelativeSizeSpan(0.85f),start,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }

    private void appendAutoModNick(SpannableStringBuilder text, LuaAutoModReport.Notice info,
                                   String nick, int color) {
        int start = text.length();
        text.append(nick);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tint(text, start, color);
        if (!info.isClickableNick(nick)) return;
        text.setSpan(new LongClickableSpan() {
            @Override public void onClick(@NonNull View widget) {
                NicknameContextMenu.performQuickAction(widget.getContext(), mConnection,
                        nick, info.channel, "whois");
            }
            @Override public boolean onLongClick(@NonNull View widget) {
                NicknameContextMenu.show(widget.getContext(), mConnection, nick, info.channel);
                return true;
            }
            @Override public void updateDrawState(@NonNull TextPaint ds) {
                ds.setColor(color);
                ds.setUnderlineText(true);
            }
        }, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static void tint(SpannableStringBuilder text, int start, int color) {
        if (start < text.length())
            text.setSpan(new ForegroundColorSpan(color), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Mask Finder rows are linked using trusted metadata, not regexes over IRC text. */
    private CharSequence decorateMaskFinder(CharSequence built, MaskFinderStatusMessageInfo info,
                                            Context context) {
        SpannableStringBuilder text = new SpannableStringBuilder(built);
        if (info.kind == MaskFinderStatusMessageInfo.Kind.BATCH) {
            int from = 0;
            for (int i = 0; i < info.nicks.size(); i++) {
                String mask = info.masks.get(i);
                final String nick = info.nicks.get(i);
                int index = text.toString().indexOf(mask, from);
                if (index < 0) continue;
                text.setSpan(new LongClickableSpan() {
                    @Override public void onClick(@NonNull View widget) {
                        NicknameContextMenu.show(widget.getContext(), mConnection,
                                nick, info.channel);
                    }

                    @Override public boolean onLongClick(@NonNull View widget) {
                        NicknameContextMenu.show(widget.getContext(), mConnection,
                                nick, info.channel);
                        return true;
                    }

                    @Override public void updateDrawState(@NonNull TextPaint ds) {
                        ds.setColor(IRCColorUtils.getBanMaskColor(context));
                        ds.setUnderlineText(false);
                    }
                }, index, index + nick.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                from = index + mask.length();
            }
        } else if (info.kind == MaskFinderStatusMessageInfo.Kind.CONTINUE) {
            int yes = text.toString().lastIndexOf("[SI]");
            int no = text.toString().lastIndexOf("[NO]");
            if (yes >= 0 && no >= 0) {
                if (info.consumed) {
                    text.replace(yes, no + 4, "[già gestito]");
                } else {
                    text.setSpan(maskChoice(info, true), yes, yes + 4,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    text.setSpan(maskChoice(info, false), no, no + 4,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        return text;
    }

    private ClickableSpan maskChoice(MaskFinderStatusMessageInfo info, boolean yes) {
        return new ClickableSpan() {
            @Override public void onClick(@NonNull View widget) {
                if (info.consumed) return;
                MaskFinderManager.get(widget.getContext()).advance(
                        mConnection.getUUID().toString(), info.searchId, yes);
                int position = mMessages.getMessages().indexOf(info);
                if (position >= 0) notifyItemChanged(position);
            }
            @Override public void updateDrawState(@NonNull TextPaint ds) {
                ds.setUnderlineText(false);
            }
        };
    }

    private CharSequence addAcceptConfirmationNickLink(CharSequence built, String rawMessage) {
        if (built == null || rawMessage == null)
            return built;
        Matcher matcher = ACCEPT_LIST_CONFIRMATION.matcher(rawMessage);
        if (!matcher.find())
            return built;
        final String nick = matcher.group(1);
        String rendered = built.toString();
        int start = rendered.indexOf(nick);
        if (start < 0)
            return built;
        SpannableStringBuilder text = new SpannableStringBuilder(built);
        text.setSpan(createPrivateChatNickSpan(nick), start, start + nick.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    private ClickableSpan createPrivateChatNickSpan(final String nick) {
        return new LongClickableSpan() {
            @Override
            public void onClick(@NonNull View widget) {
                mConnection.addStoredConversation(nick);
                if (widget.getContext() instanceof MainActivity)
                    ((MainActivity) widget.getContext()).openServer(mConnection, nick);
            }

            @Override
            public boolean onLongClick(@NonNull View widget) {
                NicknameContextMenu.show(widget.getContext(), mConnection, nick, null);
                return true;
            }

            @Override
            public void updateDrawState(@NonNull TextPaint ds) {
                ds.setUnderlineText(false);
            }
        };
    }

    private CharSequence buildCallerIdMessage(Context context, CallerIdStatusMessageInfo message) {
        SpannableStringBuilder text = new SpannableStringBuilder(
                MessageBuilder.getInstance(context).buildStatusMessage(message));
        text.append(" ");
        int start = text.length();
        text.append("[ACCETTA]");
        text.setSpan(new ClickableSpan() {
            @Override
            public void onClick(@NonNull View widget) {
                CallerIdAcceptManager.setAccepted(mConnection, message.getNick(), true);
            }

            @Override
            public void updateDrawState(@NonNull TextPaint ds) {
                super.updateDrawState(ds);
                ds.setUnderlineText(true);
            }
        }, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    private void showServiceMessageMenu(View view, StatusMessageInfo message) {
        Context context = view.getContext();
        MenuBottomSheetDialog menu = new MenuBottomSheetDialog(context);
        menu.addItem(R.string.action_copy, R.drawable.ic_content_copy, item -> {
            io.mrarm.irc.util.ClipboardUtils.copyPlainText(context,
                    message.getSender(), message.getMessage());
            return true;
        });
        menu.addItem(R.string.service_open_private_chat, R.drawable.ic_message, item -> {
            mConnection.addStoredConversation(message.getSender());
            if (context instanceof MainActivity)
                ((MainActivity) context).openServer(mConnection, message.getSender());
            return true;
        });
        menu.show();
        if (context instanceof MainActivity)
            ((MainActivity) context).setFragmentDialog(menu);
    }

    private ClickableSpan createServiceClickSpan(StatusMessageInfo message) {
        final String nick = message.getSender();
        if (!mConnection.isKnownServiceNick(nick))
            return null;
        return createPrivateChatNickSpan(nick);
    }

    public class ExpandableMessageHolder extends RecyclerView.ViewHolder {

        private ServerStatusMessagesAdapter mAdapter;
        private TextView mText;
        private TextView mExpandedText;
        private ImageView mExpandIcon;

        public ExpandableMessageHolder(View v, ServerStatusMessagesAdapter adapter) {
            super(v);
            mAdapter = adapter;
            mText = v.findViewById(R.id.chat_message);
            mExpandedText = v.findViewById(R.id.chat_expanded_message);
            mExpandIcon = v.findViewById(R.id.expand_icon);
            //setExpanded(true);

            mExpandedText.setTypeface(Typeface.MONOSPACE);
            configureSelectableText(mText);
            configureSelectableText(mExpandedText);

            v.setOnClickListener((View view) -> {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION)
                    return;
                StatusMessageInfo msg = mMessages.getMessages().get(position);
                if (msg instanceof WhoisStatusMessageInfo) {
                    UserBottomSheetDialog dialog = new UserBottomSheetDialog(view.getContext());
                    dialog.setConnection(mConnection);
                    dialog.setData(((WhoisStatusMessageInfo) msg).getWhoisInfo());
                    Dialog d = dialog.show();
                    if (view.getContext() instanceof MainActivity)
                        ((MainActivity) view.getContext()).setFragmentDialog(d);
                } else {
                    mAdapter.toggleExpandItem(position);
                }
            });
        }

        public void bind(StatusMessageInfo message) {
            if (mTypeface != null)
                mText.setTypeface(mTypeface);
            if (mFontSize != -1) {
                mText.setTextSize(TypedValue.COMPLEX_UNIT_SP, mFontSize);
                mExpandedText.setTextSize(TypedValue.COMPLEX_UNIT_SP, mFontSize);
            }

            mText.setText(AlignToPointSpan.apply(mText,
                    MessageBuilder.getInstance(mText.getContext()).buildStatusMessage(message)));

            boolean expanded = mAdapter.isExpanded(message);

            mExpandedText.setVisibility(expanded ? View.VISIBLE : View.GONE);
            mExpandIcon.setRotation(expanded ? 180.f : 0.f);

            if (!expanded)
                return;
            mExpandedText.setText(IRCColorUtils.getFormattedString(mText.getContext(),
                    message.getMessage()));
        }

    }

    private static void configureSelectableText(TextView text) {
        text.setTextIsSelectable(true);
        SelectableLinkMovementMethod.install(text);
    }

}
