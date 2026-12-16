package io.mrarm.irc.chat;

import android.app.Dialog;
import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.graphics.Typeface;
import androidx.annotation.NonNull;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.ItemTouchHelper;
import android.text.Editable;
import android.text.InputType;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.ActionMode;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.view.inputmethod.InputMethodManager;
import java.util.Objects;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.irc.util.IRCColorUtils;

import java.util.List;

import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.dto.WhoisInfo;
import io.mrarm.chatlib.irc.CommandHandlerList;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.ServerConnectionApi;
import io.mrarm.chatlib.irc.handlers.NickCommandHandler;
import io.mrarm.chatlib.irc.handlers.WhoisCommandHandler;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.lua.LuaScriptDispatcher;
import io.mrarm.irc.config.QuickCommandSettings;
import io.mrarm.irc.config.SharingSettings;
import io.mrarm.irc.dialog.UserBottomSheetDialog;
import io.mrarm.irc.upload.SimosnapUploader;
import io.mrarm.irc.util.AutoMultilineTextListener;
import io.mrarm.irc.util.ColoredTextBuilder;
import io.mrarm.irc.util.ImageViewTintUtils;
import io.mrarm.irc.util.SimpleTextWatcher;
import io.mrarm.irc.util.StyledAttributesHelper;
import io.mrarm.irc.util.YoutubeSearchHelper;
import io.mrarm.irc.util.QuickCommandHelper;
import io.mrarm.irc.util.QuickGameCommand;
import io.mrarm.irc.view.ChatAutoCompleteEditText;
import io.mrarm.irc.view.TextFormatBar;

public class ChatFragmentSendMessageHelper implements SendMessageHelper.Callback {

    private Context mContext;
    private ChatFragment mFragment;
    private View mSendContainer;
    private ChatAutoCompleteEditText mSendText;
    private AutoMultilineTextListener mSendTextMultilineHelper;
    private ChatSuggestionsAdapter mChannelMembersListAdapter;
    private View mFormatBarDivider;
    private TextFormatBar mFormatBar;
    private ImageView mSendIcon;
    private ImageView mTabIcon;
    private View mClientCommandErrorContainer;
    private TextView mClientCommandErrorText;
    private View mServerMessagesContainer;
    private View mServerMessagesCard;
    private RecyclerView mServerMessagesList;
    private ChatServerMessagesAdapter mServerMessagesListAdapter;
    private String mCurrentChannel;
    private ChannelUIData mBoundUiData;
    private boolean mTargetReady;
    private View mReplyComposer;
    private TextView mReplyComposerText;
    private MessageInfo mReplyTarget;
    private boolean mReplySending;
    private final Handler mReplyHandler = new Handler(Looper.getMainLooper());

    public ChatFragmentSendMessageHelper(ChatFragment chatFragment, View rootView) {
        mContext = rootView.getContext();
        mFragment = chatFragment;
        ServerConnectionInfo connectionInfo = mFragment.getConnectionInfo();

        mFormatBar = rootView.findViewById(R.id.format_bar);
        mFormatBarDivider = rootView.findViewById(R.id.format_bar_divider);
        mSendContainer = rootView.findViewById(R.id.send_container);
        mSendText = rootView.findViewById(R.id.send_text);
        mSendIcon = rootView.findViewById(R.id.send_button);
        mTabIcon = rootView.findViewById(R.id.tab_button);
        mReplyComposer = rootView.findViewById(R.id.send_reply_container);
        mReplyComposerText = rootView.findViewById(R.id.send_reply_text);
        rootView.findViewById(R.id.send_reply_cancel).setOnClickListener(v -> {
            if (!mReplySending) clearReply();
        });

        mSendText.setFormatBar(mFormatBar);
        mSendText.setCustomSelectionActionModeCallback(new FormatItemActionMode());

        mFormatBar.setExtraButton(R.drawable.ic_close, mContext.getString(R.string.action_close), (View v) -> {
            setFormatBarVisible(false);
        });

        RecyclerView suggestionsRecyclerView = rootView.findViewById(R.id.suggestions_list);
        suggestionsRecyclerView.setLayoutManager(new LinearLayoutManager(mContext));
        mChannelMembersListAdapter = new ChatSuggestionsAdapter(mContext, connectionInfo, null);
        mSendText.setSuggestionsListView(rootView.findViewById(R.id.suggestions_container), rootView.findViewById(R.id.suggestions_card), suggestionsRecyclerView);
        mSendText.setAdapter(mChannelMembersListAdapter);
        mSendText.setCommandListAdapter(new CommandListSuggestionsAdapter(mContext));
        mSendText.setConnectionContext(connectionInfo);
        mSendText.setImagePasteListener(uri -> uploadPastedImage(connectionInfo, uri));
        if (connectionInfo.getApiInstance() instanceof ServerConnectionApi)
            mSendText.setChannelTypes(((ServerConnectionApi) connectionInfo.getApiInstance())
                    .getServerConnectionData().getSupportList().getSupportedChannelTypes());
        rootView.findViewById(R.id.suggestions_dismiss).setOnClickListener(
                view -> mSendText.dismissDropDown());

        ImageViewTintUtils.setTint(mSendIcon, 0x54000000);
        int accentColor = StyledAttributesHelper.getColor(mContext, R.attr.colorAccent, 0);;

        mSendTextMultilineHelper = new AutoMultilineTextListener(mSendText);
        mSendText.addTextChangedListener(mSendTextMultilineHelper);
        mSendText.addTextChangedListener(new SimpleTextWatcher((Editable s) -> {
            if (s.length() > 0)
                ImageViewTintUtils.setTint(mSendIcon, accentColor);
            else
                ImageViewTintUtils.setTint(mSendIcon, 0x54000000);
            mClientCommandErrorContainer.setVisibility(View.GONE); // hide the error
        }));
        mSendText.setOnEditorActionListener((TextView v, int actionId, KeyEvent event) -> {
            sendMessage();
            return true;
        });
        mSendIcon.setOnClickListener((View view) -> {
            sendMessage();
        });

        mTabIcon.setOnClickListener((View v) -> {
            mSendText.requestTabComplete();
        });

        mClientCommandErrorContainer = rootView.findViewById(R.id.client_command_error_card);
        mClientCommandErrorText = rootView.findViewById(R.id.client_command_error_text);
        mClientCommandErrorText.setMovementMethod(new LinkMovementMethod());
        rootView.findViewById(R.id.client_command_error_close).setOnClickListener((View v) -> mClientCommandErrorContainer.setVisibility(View.GONE));

        mServerMessagesContainer = rootView.findViewById(R.id.server_messages_container);
        mServerMessagesCard = rootView.findViewById(R.id.server_messages_card);
        mServerMessagesList = rootView.findViewById(R.id.server_messages_list);
        mServerMessagesList.setLayoutManager(new LinearLayoutManager(mContext));
        mServerMessagesListAdapter = new ChatServerMessagesAdapter(mContext);
        mServerMessagesList.setAdapter(mServerMessagesListAdapter);
        mServerMessagesList.setItemAnimator(null);
        ItemTouchHelper itemTouchHelper = new ItemTouchHelper(new MyItemTouchHelperCallback());
        itemTouchHelper.attachToRecyclerView(mServerMessagesList);
        BottomSheetBehavior.from(mServerMessagesCard).addBottomSheetCallback(
                mServerMessagesBottomSheetCallback);
        rootView.findViewById(R.id.server_messages_dismiss).setOnClickListener(view -> {
            mServerMessagesContainer.setVisibility(View.GONE);
            BottomSheetBehavior.from(mServerMessagesCard).setState(BottomSheetBehavior.STATE_COLLAPSED);
            mServerMessagesListAdapter.clear();
        });

        mSendText.requestFocus();

        updateVisibility();
    }

    public void setFormatBarVisible(boolean visible) {
        if (visible) {
            mFormatBar.setVisibility(View.VISIBLE);
            mFormatBarDivider.setVisibility(View.VISIBLE);
        } else {
            mFormatBar.setVisibility(View.GONE);
            mFormatBarDivider.setVisibility(View.GONE);
        }
    }

    public void setTabButtonVisible(boolean visible) {
        RelativeLayout.LayoutParams layoutParams = (RelativeLayout.LayoutParams)
                mSendText.getLayoutParams();
        if (visible) {
            layoutParams.setMarginStart(0);
            mTabIcon.setVisibility(View.VISIBLE);
        } else {
            layoutParams.setMarginStart(mContext.getResources()
                    .getDimensionPixelSize(R.dimen.message_edit_text_margin_left));
            mTabIcon.setVisibility(View.GONE);
        }
        mSendText.setLayoutParams(layoutParams);
    }

    public void setAutocorrectEnabled(boolean enabled) {
        boolean wasMultiline =
                (mSendText.getInputType() & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (enabled)
            mSendText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        else
            mSendText.setInputType(InputType.TYPE_CLASS_TEXT);

        if (wasMultiline)
            mSendText.setInputType(mSendText.getInputType() | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    }

    public void setAlwaysMultiline(boolean multiline) {
        mSendTextMultilineHelper.setAlwaysMultiline(multiline);
    }

    public boolean beginReply(String channel, MessageInfo message) {
        if (mReplySending || channel == null || !Objects.equals(channel, mCurrentChannel)
                || !mTargetReady || !mFragment.canSendTo(channel)
                || !mFragment.getConnectionInfo().isConnected()
                || !(mFragment.getConnectionInfo().getApiInstance() instanceof IRCConnection)
                || !ReplyTarget.isEligible(message))
            return false;
        IRCConnection api = (IRCConnection) mFragment.getConnectionInfo().getApiInstance();
        if (!api.getServerConnectionData().getCapabilityManager().isEnabled("message-tags"))
            return false;
        mReplyTarget = message;
        mReplyComposerText.setText(message.getSender().getNick() + "\n"
                + ReplyQuotePreview.plainText(message.getMessage()));
        mReplyComposer.setVisibility(View.VISIBLE);
        mSendText.dismissDropDown();
        mSendText.requestFocus();
        InputMethodManager keyboard = (InputMethodManager) mContext.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null)
            keyboard.showSoftInput(mSendText, InputMethodManager.SHOW_IMPLICIT);
        return true;
    }

    private void clearReply() {
        mReplyTarget = null;
        mReplyComposerText.setText(null);
        mReplyComposer.setVisibility(View.GONE);
    }

    public void setCurrentChannel(String name) {
        if (mBoundUiData != null && Objects.equals(name, mCurrentChannel))
            return;
        saveDraft();
        clearReply();
        mCurrentChannel = name;
        mBoundUiData = mFragment.getConnectionInfo().getChatUIData().getOrCreateChannelData(name);
        mChannelMembersListAdapter.setServiceSuggestionsEnabled(name == null);
        mSendText.dismissDropDown();
        mSendText.setHistory(mBoundUiData.getSentMessageHistory());
        mSendText.setText(mBoundUiData.getCurrentText());
        mSendText.setSelection(mSendText.getText().length());
    }

    void saveDraft() {
        // A real NICK rename may already have moved this object to the new key.
        // Never reconstruct the old key or overwrite a different PVT's draft.
        if (mBoundUiData != null)
            mBoundUiData.setCurrentText(mSendText.getText());
    }

    boolean isBoundTo(ChannelUIData data) {
        return data != null && data == mBoundUiData;
    }

    void setTargetReady(boolean ready) {
        // Pager/layout changes must not invalidate the editor's IME connection.
        // Draft text stays bound to its current conversation until setCurrentChannel.
        if (mTargetReady == ready && mSendIcon.isEnabled() == ready)
            return;
        mTargetReady = ready;
        mSendIcon.setEnabled(ready);
    }

    public void setCurrentChannelMembers(List<NickWithPrefix> members) {
        mChannelMembersListAdapter.setMembers(members);
    }

    public void updateVisibility() {
        mSendContainer.setVisibility(mFragment.getConnectionInfo().isConnected() ||
                mFragment.getConnectionInfo().isConnecting() ? View.VISIBLE : View.GONE);
    }

    public void setMessageFieldTypeface(Typeface typeface) {
        mSendText.setTypeface(typeface);
        mReplyComposerText.setTypeface(typeface);
    }

    public void setMessageText(String text) {
        mSendText.setText(text);
    }

    /** Returns whether inserting a manual example would overwrite an unfinished message. */
    public boolean hasDraftText() {
        return mSendText != null && mSendText.length() > 0;
    }

    /** Safely inserts a guide command into the composer; never sends it. */
    public void insertGuideCommand(String command) {
        if (mSendText == null || command == null || !command.startsWith("/")
                || command.contains("\n") || command.contains("\r"))
            return;
        mSendText.setText(command);
        mSendText.setSelection(command.length());
        mSendText.requestFocus();
    }

    /** Inserts a nickname exactly as if that nickname had been chosen by TAB completion. */
    public void insertNicknameAsTabCompletion(String nick) {
        mSendText.insertCompletedNickname(nick);
    }

    /** Inserts a channel mention without changing the current conversation or sending it. */
    public void insertMention(String nick) {
        if (nick == null || nick.trim().isEmpty() || mCurrentChannel == null)
            return;
        String mention = nick.trim() + ": ";
        int position = Math.max(0, mSendText.getSelectionStart());
        String prefix = position > 0 && !Character.isWhitespace(mSendText.getText().charAt(position - 1))
                ? " " : "";
        mSendText.getText().insert(position, prefix + mention);
        mSendText.setSelection(position + prefix.length() + mention.length());
        mSendText.requestFocus();
    }

    private boolean uploadPastedImage(ServerConnectionInfo connection, Uri uri) {
        if (!(mContext instanceof Activity) || !SharingSettings.uploadsEnabled(mContext)
                || !mTargetReady || !mFragment.canSendTo(mCurrentChannel))
            return false;
        String channel = mCurrentChannel;
        SimosnapUploader.uploadForInsertion((Activity) mContext, connection, uri,
                url -> insertUploadedUrl(channel, url));
        return true;
    }

    private void insertUploadedUrl(String channel, String url) {
        if (channel == null ? mCurrentChannel != null : !channel.equals(mCurrentChannel)) {
            ChannelUIData data = mFragment.getConnectionInfo().getChatUIData()
                    .getOrCreateChannelData(channel);
            CharSequence current = data.getCurrentText();
            String text = current == null ? "" : current.toString();
            data.setCurrentText(text + (text.isEmpty() || Character.isWhitespace(
                    text.charAt(text.length() - 1)) ? "" : " ") + url);
            return;
        }
        int position = Math.max(0, mSendText.getSelectionStart());
        String prefix = position > 0 && !Character.isWhitespace(mSendText.getText()
                .charAt(position - 1)) ? " " : "";
        mSendText.getText().insert(position, prefix + url);
        mSendText.setSelection(position + prefix.length() + url.length());
    }

    public void sendMessage() {
        if (mReplySending)
            return;
        final String selectedChannel = mCurrentChannel;
        if (!mTargetReady || mBoundUiData == null || !mFragment.canSendTo(selectedChannel)) {
            onClientCommandError(mContext.getString(R.string.chat_target_changing));
            return;
        }
        final SpannableString draft = new SpannableString(mSendText.getText());
        String text = draft.toString().trim();
        if("/perf".equalsIgnoreCase(text)){
            LuaScriptDispatcher.get(mContext).perf(mFragment.getConnectionInfo());
            onMessageSent();return;
        }
        if(text.regionMatches(true,0,"/avatar",0,7)&&(text.length()==7||Character.isWhitespace(text.charAt(7)))){
            if(!"perf".equalsIgnoreCase(text.substring(7).trim())){onClientCommandError("Uso: /avatar perf");return;}
            LuaScriptDispatcher.get(mContext).avatarPerf(mFragment.getConnectionInfo());
            onMessageSent();return;
        }
        // Reserved local command: never transmit it to IRC, including while replying.
        if (text.regionMatches(true,0,"/archivio",0,9) &&
                (text.length()==9||Character.isWhitespace(text.charAt(9)))) {
            if (!"reset".equalsIgnoreCase(text.substring(9).trim())) {
                onClientCommandError(mContext.getString(R.string.identity_browser_reset_usage));
                return;
            }
            io.mrarm.irc.dialog.IdentityArchiveBrowser.confirmReset(mContext,null);
            onMessageSent();
            return;
        }
        if (mReplyTarget != null) {
            sendCurrentReply(text);
            return;
        }
        // Only the reserved /lua command enters the asynchronous script engine.
        // All existing aliases, quick commands and plain messages remain unchanged.
        if (text.regionMatches(true, 0, "/lua", 0, 4) &&
                (text.length() == 4 || Character.isWhitespace(text.charAt(4)))) {
            String command = text.substring(4).trim();
            if (command.isEmpty()) {
                onClientCommandError(mContext.getString(R.string.lua_command_empty));
                return;
            }
            if ("mod close".equalsIgnoreCase(command) &&
                    mFragment.getActivity() instanceof MainActivity) {
                LuaScriptDispatcher.get(mContext)
                        .showPrivateCloseDialog((MainActivity) mFragment.getActivity());
                mFragment.getConnectionInfo().getChatUIData()
                        .getOrCreateChannelData(selectedChannel)
                        .addHistoryMessage(text);
                onMessageSent();
                return;
            }
            if (!LuaScriptDispatcher.get(mContext).onCommand(
                    mFragment.getConnectionInfo(), selectedChannel, command)) {
                onClientCommandError(mContext.getString(R.string.lua_command_unavailable));
                return;
            }
            mFragment.getConnectionInfo().getChatUIData()
                    .getOrCreateChannelData(selectedChannel)
                    .addHistoryMessage(text);
            onMessageSent();
            Toast.makeText(mContext, R.string.lua_command_queued, Toast.LENGTH_SHORT).show();
            return;
        }
        if (selectedChannel == null) {
            int separator = text.indexOf(' ');
            String target = separator > 0 ? text.substring(0, separator) : text;
            if (separator > 0 && mFragment.getConnectionInfo().isKnownServiceNick(target)) {
                String serviceCommand = text.substring(separator + 1).trim();
                if (!serviceCommand.isEmpty()) {
                    mFragment.getConnectionInfo().getApiInstance().sendMessage(target,
                            serviceCommand, response -> { }, this::onServiceSendError);
                    mFragment.getConnectionInfo().getChatUIData().getOrCreateChannelData(null)
                            .addHistoryMessage(text);
                    onMessageSent();
                    return;
                }
            }
        }
        QuickCommandSettings.Command quickCommand = QuickCommandSettings.match(mContext, text);
        if (quickCommand != null) {
            String query = QuickCommandSettings.getArgument(mContext, quickCommand, text);
            if (quickCommand == QuickCommandSettings.Command.DICE ||
                    quickCommand == QuickCommandSettings.Command.COIN) {
                sendQuickGame(quickCommand, query, text, selectedChannel);
                return;
            }
            if (query.isEmpty()) {
                if (quickCommand != QuickCommandSettings.Command.TIME) {
                    onClientCommandError(mContext.getString(
                            quickCommand == QuickCommandSettings.Command.YOUTUBE ?
                                    R.string.youtube_search_empty : R.string.quick_command_empty));
                    return;
                }
            }
            String target = selectedChannel;
            if (target == null) {
                onClientCommandError(mContext.getString(R.string.quick_command_no_target));
                return;
            }
            mFragment.getConnectionInfo().getChatUIData().getOrCreateChannelData(target)
                    .addHistoryMessage(text);
            mSendText.setText("");
            Toast.makeText(mContext, R.string.quick_command_progress, Toast.LENGTH_SHORT).show();
            if (quickCommand == QuickCommandSettings.Command.YOUTUBE) {
                YoutubeSearchHelper.search(query, new YoutubeSearchHelper.Callback() {
                    @Override public void onResult(String message) { sendQuickCommandResult(target, message); }
                    @Override public void onError() {
                        onClientCommandError(mContext.getString(R.string.youtube_search_failed));
                    }
                });
            } else {
                QuickCommandHelper.execute(mContext, quickCommand, query,
                        new QuickCommandHelper.Callback() {
                            @Override public void onResult(String message) {
                                sendQuickCommandResult(target, message);
                            }
                            @Override public void onError(String message) {
                                onClientCommandError(message);
                            }
                        });
            }
            return;
        }
        SendMessageHelper.sendMessage(mContext, mFragment.getConnectionInfo(),
                selectedChannel, draft, this);
    }

    private void sendCurrentReply(String trimmed) {
        if (trimmed.isEmpty())
            return;
        String channel = mCurrentChannel;
        MessageInfo original = mReplyTarget;
        ServerConnectionInfo connection = mFragment.getConnectionInfo();
        if (channel == null || !mFragment.canSendTo(channel)
                || !connection.isConnected() || !(connection.getApiInstance() instanceof IRCConnection)) {
            onClientCommandError(mContext.getString(R.string.reply_send_failed));
            return;
        }
        SpannableString draft = new SpannableString(mSendText.getText());
        // A command must never be accidentally sent as public reply text.
        if (trimmed.startsWith("/") || QuickCommandSettings.match(mContext, trimmed) != null
                || draft.toString().indexOf('\n') >= 0 || draft.toString().indexOf('\r') >= 0) {
            onClientCommandError(mContext.getString(R.string.reply_single_line));
            return;
        }
        String body = IRCColorUtils.convertSpannableToIRCString(mContext, draft);
        ChannelUIData uiData = connection.getChatUIData().getOrCreateChannelData(channel);
        mReplySending = true;
        ((IRCConnection) connection.getApiInstance()).sendReply(channel, original.getSender().getNick(),
                original.getIrcMessageId(), body, ignored -> mReplyHandler.post(() -> {
                    mReplySending = false;
                    uiData.addHistoryMessage(draft);
                    if (mFragment.getView() == null || mFragment.getSendMessageHelper() != this)
                        return;
                    if (Objects.equals(channel, mCurrentChannel) && mReplyTarget == original) {
                        if (android.text.TextUtils.equals(draft, mSendText.getText()))
                            mSendText.setText("");
                        clearReply();
                    } else if (!Objects.equals(channel, mCurrentChannel)
                            && android.text.TextUtils.equals(draft, uiData.getCurrentText())) {
                        uiData.setCurrentText(null);
                    }
                }), error -> mReplyHandler.post(() -> {
                    mReplySending = false;
                    if (mFragment.getView() != null && mFragment.getSendMessageHelper() == this
                            && Objects.equals(channel, mCurrentChannel))
                        onClientCommandError(mContext.getString(R.string.reply_send_failed));
                }));
    }

    private void sendQuickGame(QuickCommandSettings.Command command, String argument,
                               String originalText, String target) {
        if (target == null) {
            onClientCommandError(mContext.getString(R.string.quick_command_no_target));
            return;
        }
        String trigger = QuickCommandSettings.getTrigger(mContext, command);
        String action;
        if (command == QuickCommandSettings.Command.DICE) {
            int sides;
            try {
                sides = QuickGameCommand.parseSides(argument);
            } catch (IllegalArgumentException e) {
                onClientCommandError(mContext.getString(R.string.quick_dice_invalid, trigger));
                return;
            }
            action = mContext.getString(R.string.quick_dice_action, sides,
                    QuickGameCommand.roll(sides));
        } else {
            if (!argument.isEmpty()) {
                onClientCommandError(mContext.getString(R.string.quick_coin_invalid, trigger));
                return;
            }
            action = mContext.getString(R.string.quick_coin_action, mContext.getString(
                    QuickGameCommand.heads() ? R.string.quick_coin_heads : R.string.quick_coin_tails));
        }
        if (!mFragment.getConnectionInfo().isConnected() &&
                !mFragment.getConnectionInfo().isConnecting())
            return;
        mFragment.getConnectionInfo().getChatUIData().getOrCreateChannelData(target)
                .addHistoryMessage(originalText);
        onMessageSent();
        sendQuickCommandResult(target, QuickGameCommand.ircAction(action));
    }

    private void sendQuickCommandResult(String target, String message) {
        mFragment.getConnectionInfo().getApiInstance().sendMessage(target, message,
                response -> mFragment.getActivity().runOnUiThread(() ->
                        Toast.makeText(mContext, R.string.quick_command_sent,
                                Toast.LENGTH_SHORT).show()),
                error -> mFragment.getActivity().runOnUiThread(() ->
                        onClientCommandError(mContext.getString(
                                R.string.quick_command_send_failed))));
    }

    private void onServiceSendError(Exception error) {
        mFragment.getActivity().runOnUiThread(() ->
                onClientCommandError(mContext.getString(R.string.service_message_send_failed)));
    }

    @Override
    public void onMessageSent() {
        mSendText.setText("");
    }

    @Override
    public void onRawCommandExecuted(String clientCommand, String sentCommand) {
        io.mrarm.irc.irc.AwayStateManager.get(mFragment.getConnectionInfo())
                .noteRawAwayCommand(sentCommand);
        if (sentCommand.startsWith("QUIT ") || sentCommand.equals("QUIT")) {
            mFragment.getConnectionInfo().notifyUserExecutedQuit();
        }
        setupCommandResultHandler((IRCConnection) mFragment.getConnectionInfo().getApiInstance(),
                clientCommand, sentCommand);
    }

    @Override
    public void onNoCommandHandlerFound(String message) {
        ColoredTextBuilder builder = new ColoredTextBuilder();
        builder.append(mContext.getString(R.string.command_error_not_found));
        builder.append("  ");
        builder.append(mContext.getString(R.string.command_send_raw), new ClickableSpan() {
            @Override
            public void onClick(View view) {
                io.mrarm.irc.irc.AwayStateManager.get(mFragment.getConnectionInfo())
                        .noteRawAwayCommand(message.substring(1));
                ((IRCConnection) mFragment.getConnectionInfo().getApiInstance()).sendCommandRaw(
                        message.substring(1), null, null);
                mClientCommandErrorContainer.setVisibility(View.GONE);
                mFragment.getConnectionInfo().getChatUIData().getOrCreateChannelData(null)
                        .addHistoryMessage(message);
                mSendText.setText("");
            }
        });
        onClientCommandError(builder.getSpannable());
    }

    @Override
    public void onClientCommandError(CharSequence message) {
        mClientCommandErrorText.setText(message);
        mClientCommandErrorContainer.setVisibility(View.VISIBLE);
        mSendText.dismissDropDown();
    }

    private void setupCommandResultHandler(IRCConnection connection, String clientCommand, String sentCommand) {
        String[] params = sentCommand.split(" ");
        if (params.length == 0)
            return;
        CommandHandlerList l = connection.getServerConnectionData().getCommandHandlerList();
        if (params[0].equalsIgnoreCase("WHOIS")) {
            l.getHandler(WhoisCommandHandler.class).onRequested(params.length > 1 ? params[1] : null, (WhoisInfo whoisInfo) -> {
                mFragment.getActivity().runOnUiThread(() -> {
                    UserBottomSheetDialog dialog = new UserBottomSheetDialog(mContext);
                    dialog.setConnection(mFragment.getConnectionInfo());
                    dialog.setData(whoisInfo);
                    Dialog d = dialog.show();
                    ((MainActivity) mFragment.getActivity()).setFragmentDialog(d);
                });
            }, (String n, int i, String m) -> {
                notifyCommandFailed(clientCommand, m);
            });
        } else if (params[0].equalsIgnoreCase("NICK")) {
            if (params.length > 1 && params[1].equals(connection.getServerConnectionData().getUserNick()))
                return;
            l.getHandler(NickCommandHandler.class).onRequested(params.length > 1 ? params[1] : null, null, (String n, int i, String m) -> {
                notifyCommandFailed(clientCommand, m);
            });
        } else if (params[0].equalsIgnoreCase("JOIN")) {
            if (params.length < 2)
                return;
            mFragment.setAutoOpenChannel(params[1]);
        }
    }

    private void notifyCommandFailed(String command, CharSequence message) {
        if (mFragment.getActivity() == null)
            return;
        mFragment.getActivity().runOnUiThread(() -> {
            mServerMessagesListAdapter.addItem(new ChatServerMessagesAdapter.CommandErrorItem(mServerMessagesListAdapter, command, message, mCommandErrorClickListener));
            BottomSheetBehavior b = BottomSheetBehavior.from(mServerMessagesCard);
            if (b.getState() != BottomSheetBehavior.STATE_EXPANDED)
                b.setState(BottomSheetBehavior.STATE_COLLAPSED);
            mServerMessagesContainer.setVisibility(View.VISIBLE);
        });
    }


    public boolean hasSendMessageTextSelection() {
        return (mSendText != null && mSendText.getSelectionEnd() - mSendText.getSelectionStart() > 0);
    }

    private final BottomSheetBehavior.BottomSheetCallback mServerMessagesBottomSheetCallback = new BottomSheetBehavior.BottomSheetCallback() {

        @Override
        public void onStateChanged(@NonNull View bottomSheet, int newState) {
            if (newState == BottomSheetBehavior.STATE_HIDDEN) {
                mServerMessagesContainer.setVisibility(View.GONE);
                mServerMessagesListAdapter.clear();
            }
        }

        @Override
        public void onSlide(@NonNull View bottomSheet, float slideOffset) {
        }

    };

    private final ChatServerMessagesAdapter.CommandErrorItem.OnClickListener mCommandErrorClickListener = (ChatServerMessagesAdapter.CommandErrorItem i) -> {
        mSendText.setText(i.getCommand());
        mSendText.setSelection(i.getCommand().length());
        mServerMessagesListAdapter.removeItem(i);
        if (mServerMessagesListAdapter.getItemCount() == 0)
            mServerMessagesContainer.setVisibility(View.GONE);
    };


    private class FormatItemActionMode implements ActionMode.Callback {

        private MenuItem mFormatMenuItem;

        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            mFormatMenuItem = menu.add(R.string.message_format)
                    .setIcon(R.drawable.ic_text_format);
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            return false;
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            if (mFormatMenuItem == item) {
                setFormatBarVisible(true);
                return true;
            }
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {
        }

    }

    private class MyItemTouchHelperCallback extends ItemTouchHelper.Callback {

        @Override
        public boolean isLongPressDragEnabled() {
            return false;
        }

        @Override
        public boolean isItemViewSwipeEnabled() {
            return true;
        }

        @Override
        public int getMovementFlags(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder) {
            return makeMovementFlags(0, ItemTouchHelper.START | ItemTouchHelper.END);
        }

        @Override
        public boolean onMove(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder,
                              RecyclerView.ViewHolder target) {
            return false;
        }

        @Override
        public void onSwiped(RecyclerView.ViewHolder viewHolder, int i) {
            int position = viewHolder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION)
                return;
            mServerMessagesListAdapter.removeItem(position);
            if (mServerMessagesListAdapter.getItemCount() == 0)
                mServerMessagesContainer.setVisibility(View.GONE);
        }

    }
}
