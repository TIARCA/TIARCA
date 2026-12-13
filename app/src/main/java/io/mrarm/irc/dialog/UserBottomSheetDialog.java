package io.mrarm.irc.dialog;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.app.Activity;
import android.content.DialogInterface;
import android.text.InputType;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Spinner;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import io.mrarm.chatlib.ChatApi;
import io.mrarm.chatlib.dto.WhoisInfo;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.NoSuchChannelException;
import io.mrarm.chatlib.irc.ChannelData;
import io.mrarm.chatlib.irc.IRCConnection;
import io.mrarm.chatlib.irc.NumericReplyException;
import io.mrarm.chatlib.irc.handlers.WhoisCommandHandler;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.chatlib.user.UserInfo;
import io.mrarm.irc.MainActivity;
import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.util.AdvancedDividerItemDecoration;
import io.mrarm.irc.irc.WhowasCommandHandler;
import io.mrarm.irc.config.SharingSettings;
import io.mrarm.irc.config.OperatorReasonSettings;
import io.mrarm.irc.util.ChannelOperatorUtils;
import io.mrarm.irc.util.SimosnapAvatarLoader;
import io.mrarm.irc.util.SimosnapAvatarManager;

public class UserBottomSheetDialog {

    private Context mContext;
    private StatusBarColorBottomSheetDialog mDialog;
    private RecyclerView mRecyclerView;
    private ItemAdapter mAdapter;

    private ServerConnectionInfo mConnection;
    private String mNick;
    private String mUser;
    private String mHost;
    private String mRealName;
    private String mAccount;
    private String mAuthenticatedAccount;
    private String mCountryCode;
    private String mSourceChannel;
    private boolean mSourceChannelExplicit;
    private boolean mHistoricalData;
    private boolean mTargetPresent;
    private List<String> mPendingChannelChoices;
    private boolean mAway;
    private boolean mShowOperatorActionsAfterData;
    private boolean mWhoisRetryAvailable;
    private int mWhoisRequestSequence;
    private List<Pair<String, String>> mEntries = new ArrayList<>();

    private HeaderHelper mHeader;

    public UserBottomSheetDialog(Context context) {
        mContext = context;
    }

    public void setConnection(ServerConnectionInfo connection) {
        mConnection = connection;
    }

    /**
     * Sets the chat channel from which this WHOIS panel was opened. Operator actions are
     * deliberately unavailable for server-status and private-message panels.
     */
    public void setSourceChannel(String channel) {
        mSourceChannel = isChannelName(channel) ? channel : null;
        mSourceChannelExplicit = mSourceChannel != null;
        refreshChannelState();
    }

    public void requestData(String nick, ChatApi connection) {
        final int requestSequence = ++mWhoisRequestSequence;
        mWhoisRetryAvailable = false;
        mEntries.clear();
        mEntries.add(new Pair<>(mContext.getString(R.string.action_whois),
                mContext.getString(R.string.whois_lookup_loading)));
        if (mAdapter != null)
            mAdapter.notifyDataSetChanged();
        mHost = null;
        mAuthenticatedAccount = null;
        mCountryCode = null;
        mAccount = SimosnapAvatarManager.resolveAccount(mConnection, nick, null);
        setUser(nick, null, null, false);
        connection.sendWhois(nick, info ->
                dispatchWhoisUpdate(requestSequence, () -> setData(info)), error -> {
            if (error instanceof NumericReplyException &&
                    ((NumericReplyException) error).getErrorCommandId() == WhoisCommandHandler.ERR_NOSUCHNICK) {
                dispatchWhoisUpdate(requestSequence, () -> requestWhowas(nick, requestSequence));
            } else {
                dispatchWhoisUpdate(requestSequence, this::showWhoisFailed);
            }
        });
    }

    private void dispatchWhoisUpdate(int requestSequence, Runnable update) {
        Runnable currentUpdate = () -> {
            if (requestSequence == mWhoisRequestSequence)
                update.run();
        };
        if (mRecyclerView != null)
            mRecyclerView.post(currentUpdate);
        else if (mContext instanceof Activity)
            ((Activity) mContext).runOnUiThread(currentUpdate);
        else
            currentUpdate.run();
    }

    private void showWhoisFailed() {
        mWhoisRetryAvailable = true;
        mEntries.clear();
        mEntries.add(new Pair<>(mContext.getString(R.string.action_whois),
                mContext.getString(R.string.whois_lookup_failed_retry)));
        if (mAdapter != null)
            mAdapter.notifyDataSetChanged();
    }

    public void setData(WhoisInfo info) {
        mWhoisRetryAvailable = false;
        mEntries.clear();
        mHistoricalData = false;
        mHost = info.getHost();
        mAuthenticatedAccount = info.getLoggedInAsAccount();
        mCountryCode = info.getCountryCode();
        mAccount = SimosnapAvatarManager.resolveAccount(
                mConnection, info.getNick(), mAuthenticatedAccount);
        String awayMessage = info.getAwayMessage();
        boolean away = awayMessage != null;
        UserInfo knownUser = getKnownUser(info.getNick());
        if (knownUser != null && knownUser.isAway()) {
            away = true;
            awayMessage = knownUser.getAwayMessage();
        }
        setUser(info.getNick(), info.getUser(), info.getRealName(), away);
        if (awayMessage != null)
            addEntry(R.string.user_away, awayMessage);
        addEntry(R.string.user_hostname, info.getHost());
        if (info.getServer() != null)
            addEntry(R.string.user_server, mContext.getString(R.string.user_server_format, info.getServer(), info.getServerInfo()));
        if (info.getChannels() != null) {
            StringBuilder b = new StringBuilder();
            for (WhoisInfo.ChannelWithNickPrefixes channel : info.getChannels()) {
                if (b.length() > 0)
                    b.append(mContext.getString(R.string.text_comma));
                if (channel.getPrefixes() != null)
                    b.append(channel.getPrefixes());
                b.append(channel.getChannel());
            }
            addEntry(R.string.user_channels, b.toString());
        }
        if (info.getIdleSeconds() > 0)
            addEntry(R.string.user_idle, formatTime(info.getIdleSeconds()));
        if (info.getLoggedInAsAccount() != null)
            addEntry(R.string.user_account, info.getLoggedInAsAccount());
        if (info.isOperator()) {
            addEntry(R.string.user_server_op, mContext.getString(R.string.user_server_op_desc));
            if (mConnection != null && mConnection.isTrustedService(info.getNick(),
                    info.getUser(), info.getHost()))
                mConnection.rememberServiceNick(info.getNick());
        }
        if (info.isConnectionSecure())
            addEntry(R.string.user_secure, mContext.getString(R.string.user_secure_desc));
        if (mAdapter != null)
            mAdapter.notifyDataSetChanged();
        resolveManualChannel(info);
        refreshChannelState();
        showOperatorActionsWhenReady();
    }

    private void requestWhowas(String nick, int requestSequence) {
        if (mConnection == null || !(mConnection.getApiInstance() instanceof IRCConnection)) {
            showWhoisFailed();
            return;
        }
        IRCConnection connection = (IRCConnection) mConnection.getApiInstance();
        WhowasCommandHandler handler = WhowasCommandHandler.getOrInstall(
                connection.getServerConnectionData());
        handler.request(nick, new WhowasCommandHandler.Callback() {
            @Override public void onResult(List<WhowasCommandHandler.Result> results) {
                if (results.isEmpty()) {
                    dispatchWhoisUpdate(requestSequence, UserBottomSheetDialog.this::showWhoisFailed);
                    return;
                }
                WhowasCommandHandler.Result result = results.get(0);
                dispatchWhoisUpdate(requestSequence, () -> setHistoricalData(result));
            }
            @Override public void onError(String message) {
                dispatchWhoisUpdate(requestSequence, UserBottomSheetDialog.this::showWhoisFailed);
            }
        });
        connection.sendCommandRaw("WHOWAS " + nick, null, null);
    }

    private void setHistoricalData(WhowasCommandHandler.Result result) {
        mWhoisRetryAvailable = false;
        mEntries.clear();
        mHistoricalData = true;
        mHost = result.host;
        mAccount = null;
        setUser(result.nick, result.user, result.realName, false);
        addEntry(R.string.operator_historical_data,
                mContext.getString(R.string.operator_historical_data_desc));
        addEntry(R.string.user_hostname, result.host);
        if (result.server != null)
            addEntry(R.string.user_server, result.server);
        if (result.disconnectTime != null)
            addEntry(R.string.whowas_disconnected_at, java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM).format(result.disconnectTime));
        if (result.serverInfo != null)
            addEntry(R.string.whowas_server_info, result.serverInfo);
        if (mAdapter != null)
            mAdapter.notifyDataSetChanged();
        refreshChannelState();
        showOperatorActionsWhenReady();
    }

    private String formatTime(int seconds) {
        if (seconds >= TimeUnit.DAYS.toSeconds(2L)) {
            int days = (int) TimeUnit.SECONDS.toDays(seconds);
            return mContext.getResources().getQuantityString(R.plurals.time_days, days, days);
        }
        if (seconds >= TimeUnit.HOURS.toSeconds(2L)) {
            int days = (int) TimeUnit.SECONDS.toHours(seconds);
            return mContext.getResources().getQuantityString(R.plurals.time_hours, days, days);
        }
        if (seconds >= TimeUnit.MINUTES.toSeconds(2L)) {
            int days = (int) TimeUnit.SECONDS.toMinutes(seconds);
            return mContext.getResources().getQuantityString(R.plurals.time_minutes, days, days);
        }
        return mContext.getResources().getQuantityString(R.plurals.time_seconds, seconds, seconds);
    }

    public void setUser(String nick, String user, String realName, boolean away) {
        mNick = nick;
        mUser = user;
        mRealName = realName;
        mAway = away;
        updateDialogStatusBarColor();
        if (mHeader != null)
            mHeader.bind();
    }

    public void addEntry(int titleId, String value) {
        addEntry(mContext.getString(titleId), value);
    }

    public void addEntry(String title, String value) {
        mEntries.add(new Pair<>(title, value));
        if (mAdapter != null)
            mAdapter.notifyItemInserted(mEntries.size() - 1);
    }

    private void resolveManualChannel(WhoisInfo info) {
        if (mSourceChannelExplicit || mConnection == null || info.getChannels() == null)
            return;
        Set<String> targetChannels = new HashSet<>();
        for (WhoisInfo.ChannelWithNickPrefixes item : info.getChannels())
            targetChannels.add(item.getChannel().toLowerCase(Locale.ROOT));
        List<String> eligible = new ArrayList<>();
        if (mConnection.getApiInstance() instanceof IRCConnection) {
            ServerConnectionData data = ((IRCConnection) mConnection.getApiInstance())
                    .getServerConnectionData();
            for (String channel : data.getJoinedChannelList()) {
                if (targetChannels.contains(channel.toLowerCase(Locale.ROOT)) && hasOperatorPrivileges(channel) &&
                        isNickPresent(channel, mNick))
                    eligible.add(channel);
            }
        }
        if (eligible.size() == 1) {
            mSourceChannel = eligible.get(0);
            mPendingChannelChoices = null;
        } else if (eligible.size() > 1) {
            mSourceChannel = null;
            mPendingChannelChoices = eligible;
        } else {
            mSourceChannel = null;
            mPendingChannelChoices = null;
        }
    }

    private void refreshChannelState() {
        mTargetPresent = mSourceChannel != null && isNickPresent(mSourceChannel, mNick);
        if (mDialog != null) {
            View button = mDialog.findViewById(R.id.operator_button);
            if (button != null)
                button.setVisibility(mSourceChannel != null && hasOperatorPrivileges(mSourceChannel)
                        ? View.VISIBLE : View.GONE);
        }
    }

    private boolean hasOperatorPrivileges(String channel) {
        return hasOperatorPrivileges(mConnection, channel);
    }

    private boolean isNickPresent(String channel, String nick) {
        return findMember(channel, nick) != null;
    }

    private NickWithPrefix findMember(String channel, String nick) {
        if (channel == null || nick == null || mConnection == null ||
                !(mConnection.getApiInstance() instanceof IRCConnection))
            return null;
        try {
            ChannelData channelData = ((IRCConnection) mConnection.getApiInstance())
                    .getServerConnectionData().getJoinedChannelData(channel);
            for (NickWithPrefix member : channelData.getMembersAsNickPrefixList()) {
                if (nick.equalsIgnoreCase(member.getNick()))
                    return member;
            }
        } catch (NoSuchChannelException | RuntimeException ignored) { }
        return null;
    }

    private void showChannelChooser() {
        if (mPendingChannelChoices == null || mPendingChannelChoices.isEmpty())
            return;
        String[] channels = mPendingChannelChoices.toArray(new String[0]);
        new AlertDialog.Builder(mContext)
                .setTitle(R.string.operator_choose_channel)
                .setItems(channels, (dialog, which) -> {
                    mSourceChannel = channels[which];
                    mPendingChannelChoices = null;
                    refreshChannelState();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void create() {
        View view = LayoutInflater.from(mContext).inflate(R.layout.dialog_bottom_user, null);

        mRecyclerView = view.findViewById(R.id.list);
        mRecyclerView.setLayoutManager(new LinearLayoutManager(mContext));
        mRecyclerView.addItemDecoration(new AdvancedDividerItemDecoration(mContext));

        mHeader = new HeaderHelper(view.findViewById(R.id.header));
        mHeader.bind();

        mRecyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                mHeader.updateScrollY();
            }
        });

        mAdapter = new ItemAdapter();
        mRecyclerView.setAdapter(mAdapter);

        View operatorButton = view.findViewById(R.id.operator_button);
        operatorButton.setVisibility(mSourceChannel != null && hasOperatorPrivileges(mSourceChannel)
                ? View.VISIBLE : View.GONE);
        operatorButton.setOnClickListener((View v) -> showOperatorMenu());

        view.findViewById(R.id.ignore_button).setOnClickListener(v ->
                IgnoreUserDialog.show(mContext, mConnection, mNick, mUser, mHost));

        View fileButton = view.findViewById(R.id.file_button);
        fileButton.setVisibility(SharingSettings.hasAnySendOption(mContext)
                ? View.VISIBLE : View.GONE);
        fileButton.setOnClickListener(v -> {
            if (mContext instanceof MainActivity && mConnection != null &&
                    isSafeIrcParameter(mNick)) {
                SimosnapSendMenu.show((MainActivity) mContext, mConnection, mNick);
                mDialog.cancel();
            }
        });

        view.findViewById(R.id.message_button).setOnClickListener((View v) -> {
            io.mrarm.irc.irc.CallerIdAcceptManager.acceptOutgoingPrivateConversation(mConnection, mNick);
            List<String> l = new ArrayList<>();
            l.add(mNick);
            mConnection.getApiInstance().joinChannels(l, (Void vo) -> {
                view.post(() -> {
                    if (mContext instanceof MainActivity)
                        ((MainActivity) mContext).openServer(mConnection, mNick);
                    mDialog.cancel();
                });
            }, null);
        });

        mDialog = new StatusBarColorBottomSheetDialog(mContext);
        mDialog.setContentView(view);
        int compatMaxHeight = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_height_compact_activate);
        mDialog.getWindow().getDecorView().addOnLayoutChangeListener((View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) -> {
            if (bottom - top == oldBottom - oldTop)
                return;
            view.post(() -> {
                BottomSheetBehavior behaviour = BottomSheetBehavior.from(mDialog.
                        findViewById(R.id.design_bottom_sheet));
                view.setMinimumHeight(bottom - top);
                mHeader.setCompactMode(behaviour.getPeekHeight() < compatMaxHeight);
            });
        });
        updateDialogStatusBarColor();
    }

    private void showOperatorMenu() {
        if (mSourceChannel == null || mConnection == null)
            return;
        mTargetPresent = isNickPresent(mSourceChannel, mNick);
        if (!hasOperatorPrivileges(mSourceChannel)) {
            Toast.makeText(mContext, R.string.operator_not_authorised, Toast.LENGTH_LONG).show();
            refreshChannelState();
            return;
        }

        new OperatorActionsComposerDialog(mContext, mConnection, mSourceChannel,
                mNick, mUser, mHost, mRealName, mAuthenticatedAccount, mCountryCode,
                mTargetPresent).show();
    }

    private void showKickDialog(boolean kickban) {
        if (kickban && !isSafeIrcParameter(mHost))
            return;
        showKickDialog(kickban ? "*!*@" + mHost : null,
                kickban ? R.string.operator_kickban : R.string.operator_kick);
    }

    /** Shared eligibility check for nickname context actions. */
    public static boolean hasOperatorPrivileges(ServerConnectionInfo connection, String channel) {
        if (connection == null || !(connection.getApiInstance() instanceof IRCConnection) || channel == null)
            return false;
        IRCConnection irc = (IRCConnection) connection.getApiInstance();
        String ownNick = irc.getServerConnectionData().getUserNick();
        try {
            ChannelData channelData = irc.getServerConnectionData().getJoinedChannelData(channel);
            for (NickWithPrefix member : channelData.getMembersAsNickPrefixList()) {
                if (!ownNick.equalsIgnoreCase(member.getNick()) || member.getNickPrefixes() == null)
                    continue;
                String prefixes = member.getNickPrefixes().toString();
                ModeList supportedPrefixes = irc.getServerConnectionData().getSupportList()
                        .getSupportedNickPrefixes();
                ModeList supportedModes = irc.getServerConnectionData().getSupportList()
                        .getSupportedNickPrefixModes();
                for (int i = 0; i < prefixes.length(); i++) {
                    int index = supportedPrefixes.find(prefixes.charAt(i));
                    if (index >= 0 && index < supportedModes.length()) {
                        char mode = supportedModes.get(index);
                        if (mode == 'h' || mode == 'o' || mode == 'a' || mode == 'q')
                            return true;
                    }
                    char prefix = prefixes.charAt(i);
                    if (prefix == '%' || prefix == '@' || prefix == '&' || prefix == '~')
                        return true;
                }
                return false;
            }
        } catch (NoSuchChannelException | RuntimeException ignored) { }
        return false;
    }

    /** Opens the established moderation menu after WHOIS/WHOWAS has supplied host and ident data. */
    public static void showOperatorActions(Context context, ServerConnectionInfo connection, String nick,
                                           String sourceChannel) {
        if (context == null || connection == null || nick == null || nick.trim().isEmpty())
            return;
        UserBottomSheetDialog dialog = new UserBottomSheetDialog(context);
        dialog.setConnection(connection);
        dialog.setSourceChannel(sourceChannel);
        dialog.mShowOperatorActionsAfterData = true;
        dialog.requestData(nick.trim(), connection.getApiInstance());
    }

    private void showOperatorActionsWhenReady() {
        if (!mShowOperatorActionsAfterData)
            return;
        mShowOperatorActionsAfterData = false;
        if (mContext instanceof android.app.Activity)
            ((android.app.Activity) mContext).runOnUiThread(this::showOperatorMenu);
        else
            showOperatorMenu();
    }

    private UserInfo getKnownUser(String nick) {
        if (mConnection == null || mConnection.getApiInstance() == null)
            return null;
        try {
            return mConnection.getApiInstance().getUserInfoApi()
                    .getUser(nick, null, null, null, null).get();
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Opens the normal kickban confirmation for historical WHOWAS masks. */
    public static void showHistoricalKickban(Context context, ServerConnectionInfo connection,
                                   String nick, String banMask, int actionId) {
        if (context == null || connection == null || nick == null || banMask == null ||
      !(connection.getApiInstance() instanceof IRCConnection))
  return;
        List<String> eligible = new ArrayList<>();
        ServerConnectionData data = ((IRCConnection) connection.getApiInstance()).getServerConnectionData();
        for (String channel : data.getJoinedChannelList()) {
  if (hasOperatorPrivileges(connection, channel))
      eligible.add(channel);
        }
        if (eligible.isEmpty()) {
  Toast.makeText(context, R.string.operator_no_eligible_channels, Toast.LENGTH_LONG).show();
  return;
        }
        java.util.function.Consumer<String> open = channel -> {
  UserBottomSheetDialog dialog = new UserBottomSheetDialog(context);
  dialog.setConnection(connection);
  dialog.mNick = nick;
  dialog.mSourceChannel = channel;
  dialog.mTargetPresent = false;
  dialog.showKickDialog(banMask, actionId);
        };
        if (eligible.size() == 1) {
  open.accept(eligible.get(0));
        } else {
  String[] channels = eligible.toArray(new String[0]);
  new AlertDialog.Builder(context)
          .setTitle(R.string.operator_choose_channel)
          .setItems(channels, (d, which) -> open.accept(channels[which]))
          .setNegativeButton(R.string.action_cancel, null)
          .show();
        }
    }

    private void showKickbanIdentDialog() {
        if (!isSafeIrcParameter(mUser)) {
            Toast.makeText(mContext, R.string.operator_ident_unavailable, Toast.LENGTH_LONG).show();
            return;
        }
        showKickDialog("*!" + mUser + "@*", R.string.operator_kickban_ident);
    }

    private void showKickDialog(String banMask, int actionId) {
        boolean kickban = banMask != null;
        if (!isSafeIrcParameter(mNick) || (!mTargetPresent && !kickban) ||
                (kickban && !isSafeIrcParameter(banMask)))
            return;

        EditText reason = new EditText(mContext);
        reason.setHint(R.string.operator_reason_optional);
        reason.setSingleLine(true);
        new AlertDialog.Builder(mContext)
                .setTitle(actionId)
                .setMessage(mContext.getString(R.string.operator_confirm_action,
                        mContext.getString(actionId), mNick, mSourceChannel))
                .setView(createReasonInput(reason))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_ok, (dialog, which) -> {
                    String kickCommand = "KICK " + mSourceChannel + " " + mNick;
                    String value = sanitiseReason(reason.getText().toString());
                    if (!value.isEmpty())
                        kickCommand += " :" + value;
                    if (kickban && mTargetPresent) {
                        // Some networks enforce a newly set ban immediately. Kick first so the
                        // operator-provided reason is not lost with a subsequent 441 reply.
                        sendRawCommand(kickCommand);
                        sendRawCommand("MODE " + mSourceChannel + " +b " + banMask);
                    } else if (kickban) {
                        sendRawCommand("MODE " + mSourceChannel + " +b " + banMask);
                    } else if (mTargetPresent) {
                        sendRawCommand(kickCommand);
                    }
                })
                .show();
    }

    private void showTbanDialog() {
        if (!isSafeIrcParameter(mHost))
            return;

        LinearLayout fields = new LinearLayout(mContext);
        fields.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * mContext.getResources().getDisplayMetrics().density);
        fields.setPadding(padding, 0, padding, 0);
        EditText duration = new EditText(mContext);
        duration.setHint(R.string.operator_duration);
        duration.setText("3h");
        duration.setSelectAllOnFocus(true);
        duration.setSingleLine(true);
        duration.setInputType(InputType.TYPE_CLASS_TEXT);
        EditText mask = new EditText(mContext);
        mask.setHint(R.string.operator_mask);
        mask.setText("*!*@" + mHost);
        mask.setSingleLine(true);
        EditText reason = new EditText(mContext);
        reason.setHint(R.string.operator_reason_optional);
        reason.setSingleLine(true);
        fields.addView(duration);
        fields.addView(mask);
        fields.addView(createReasonInput(reason, false));
        AlertDialog dialog = new AlertDialog.Builder(mContext)
                .setTitle(R.string.operator_tban)
                .setMessage(mContext.getString(R.string.operator_confirm_action,
                        mContext.getString(R.string.operator_tban), mNick, mSourceChannel))
                .setView(fields)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_ok, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String value = duration.getText().toString().trim();
                    if (!value.matches("(?i)[1-9][0-9]*[smhdw]")) {
                        duration.setError(mContext.getString(R.string.operator_invalid_duration));
                        return;
                    }
                    String maskValue = mask.getText().toString().trim();
                    if (!isSafeIrcParameter(maskValue)) {
                        mask.setError(mContext.getString(R.string.operator_invalid_mask));
                        return;
                    }
                    if (mTargetPresent && isSafeIrcParameter(mNick)) {
                        String kickCommand = "KICK " + mSourceChannel + " " + mNick;
                        String reasonValue = sanitiseReason(reason.getText().toString());
                        if (!reasonValue.isEmpty())
                            kickCommand += " :" + reasonValue;
                        sendRawCommand(kickCommand);
                    }
                    sendRawCommand("TBAN " + mSourceChannel + " " + value + " " + maskValue);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private View createReasonInput(EditText reason) {
        return createReasonInput(reason, true);
    }

    private View createReasonInput(EditText reason, boolean addPadding) {
        LinearLayout container = new LinearLayout(mContext);
        container.setOrientation(LinearLayout.VERTICAL);
        if (addPadding) {
            int padding = (int) (20 * mContext.getResources().getDisplayMetrics().density);
            container.setPadding(padding, 0, padding, 0);
        }
        List<String> options = new ArrayList<>(OperatorReasonSettings.getReasons(mContext));
        int customReasonPosition = options.size();
        options.add(mContext.getString(R.string.operator_custom_reason));
        Spinner spinner = new Spinner(mContext);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(mContext,
                R.layout.simple_spinner_item, android.R.id.text1, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                       int position, long id) {
                if (position == customReasonPosition) {
                    if (reason.getVisibility() != View.VISIBLE) {
                        reason.setText("");
                    }
                    reason.setVisibility(View.VISIBLE);
                    focusAndShowReasonKeyboard(reason);
                } else {
                    reason.setText(options.get(position));
                    if (reason.getVisibility() == View.VISIBLE) {
                        InputMethodManager inputMethodManager = (InputMethodManager) mContext
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (inputMethodManager != null)
                            inputMethodManager.hideSoftInputFromWindow(reason.getWindowToken(), 0);
                        reason.clearFocus();
                        reason.setVisibility(View.GONE);
                    }
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });
        reason.setEnabled(true);
        reason.setFocusable(true);
        reason.setFocusableInTouchMode(true);
        reason.setVisibility(View.GONE);
        container.addView(spinner);
        // Keep the editor in the hierarchy before AlertDialog.show(). AlertDialog otherwise
        // treats the custom view as having no text input and may mark its window as unable to
        // interact with the IME; adding an EditText later does not undo that window flag.
        container.addView(reason);
        return container;
    }

    /** Requests the IME after the Spinner popup has returned window focus to the dialog. */
    private void focusAndShowReasonKeyboard(EditText reason) {
        reason.requestFocus();
        if (reason.hasWindowFocus()) {
            requestReasonKeyboard(reason);
            return;
        }

        ViewTreeObserver observer = reason.getViewTreeObserver();
        ViewTreeObserver.OnWindowFocusChangeListener listener =
                new ViewTreeObserver.OnWindowFocusChangeListener() {
            @Override public void onWindowFocusChanged(boolean hasFocus) {
                if (!hasFocus)
                    return;
                ViewTreeObserver currentObserver = reason.getViewTreeObserver();
                if (currentObserver.isAlive())
                    currentObserver.removeOnWindowFocusChangeListener(this);
                requestReasonKeyboard(reason);
            }
        };
        observer.addOnWindowFocusChangeListener(listener);
        // Cover the race where the popup returned focus between the check and registration.
        reason.post(() -> {
            if (!reason.hasWindowFocus())
                return;
            ViewTreeObserver currentObserver = reason.getViewTreeObserver();
            if (currentObserver.isAlive())
                currentObserver.removeOnWindowFocusChangeListener(listener);
            requestReasonKeyboard(reason);
        });
    }

    private void requestReasonKeyboard(EditText reason) {
        reason.post(() -> {
            if (reason.getVisibility() != View.VISIBLE || !reason.isFocused() ||
                    !reason.hasWindowFocus() || reason.getWindowToken() == null)
                return;
            WindowInsetsControllerCompat controller = mContext instanceof Activity
                    ? WindowCompat.getInsetsController(((Activity) mContext).getWindow(), reason)
                    : null;
            if (controller != null)
                controller.show(WindowInsetsCompat.Type.ime());
            InputMethodManager inputMethodManager = (InputMethodManager) mContext
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethodManager != null)
                inputMethodManager.showSoftInput(reason, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void showMaskCommandDialog(int actionId, String commandPrefix, String defaultMask) {
        EditText mask = new EditText(mContext);
        mask.setHint(R.string.operator_mask);
        mask.setText(defaultMask);
        mask.setSelectAllOnFocus(true);
        mask.setSingleLine(true);
        AlertDialog dialog = new AlertDialog.Builder(mContext)
                .setTitle(actionId)
                .setMessage(mContext.getString(R.string.operator_confirm_action,
                        mContext.getString(actionId), mNick, mSourceChannel))
                .setView(mask)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_ok, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String value = mask.getText().toString().trim();
                    if (!isSafeIrcParameter(value)) {
                        mask.setError(mContext.getString(R.string.operator_invalid_mask));
                        return;
                    }
                    sendRawCommand(commandPrefix + value);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void showSimpleConfirmation(int actionId, String command) {
        if (!isSafeIrcParameter(mNick))
            return;
        new AlertDialog.Builder(mContext)
                .setTitle(R.string.operator_confirm_title)
                .setMessage(mContext.getString(R.string.operator_confirm_action,
                        mContext.getString(actionId), mNick, mSourceChannel))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_ok,
                        (dialog, which) -> sendRawCommand(command))
                .show();
    }

    private void sendRawCommand(String command) {
        if (mConnection == null || !(mConnection.getApiInstance() instanceof IRCConnection))
            return;
        ((IRCConnection) mConnection.getApiInstance()).sendCommandRaw(command, null, null);
        Toast.makeText(mContext, R.string.operator_command_sent, Toast.LENGTH_SHORT).show();
    }

    private static boolean isChannelName(String value) {
        if (value == null || value.length() < 2)
            return false;
        char prefix = value.charAt(0);
        return prefix == '#' || prefix == '&' || prefix == '+' || prefix == '!';
    }

    private static boolean isSafeIrcParameter(String value) {
        return value != null && !value.isEmpty() && !value.matches(".*[\\s\\r\\n].*");
    }

    private static String sanitiseReason(String value) {
        return value.trim().replace('\r', ' ').replace('\n', ' ');
    }

    private void updateDialogStatusBarColor() {
        if (mDialog == null)
            return;
        if (mHistoricalData)
            mDialog.setStatusBarColor(ContextCompat.getColor(mContext, R.color.userOfflineColorPrimaryDark));
        else if (mAway)
            mDialog.setStatusBarColor(ContextCompat.getColor(mContext, R.color.userAwayColorPrimaryDark));
        else
            mDialog.setStatusBarColor(ContextCompat.getColor(mContext, R.color.colorPrimaryDark));
    }

    public BottomSheetDialog show() {
        if (mDialog == null)
            create();
        mDialog.show();
        if (mPendingChannelChoices != null)
            mDialog.getWindow().getDecorView().post(this::showChannelChooser);
        return mDialog;
    }

    private class ItemAdapter extends RecyclerView.Adapter {

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.dialog_bottom_user_entry, parent, false);
            return new EntryHolder(view);
        }

        private boolean hasArchiveAction() {
            return mConnection!=null && !mConnection.getIdentityArchiveNetwork().isEmpty();
        }

        private boolean isArchiveAction(int position) {
            return hasArchiveAction() && position==mEntries.size();
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            Pair<String,String> entry=isArchiveAction(position)
                    ?new Pair<>(mContext.getString(R.string.identity_browser_title),
                            mContext.getString(R.string.identity_browser_whois_hint))
                    :mEntries.get(position);
            ((EntryHolder) holder).bind(entry);
        }

        @Override
        public int getItemCount() {
            return mEntries.size()+(hasArchiveAction()?1:0);
        }

        private class EntryHolder extends RecyclerView.ViewHolder {
            private TextView mTitle;
            private TextView mValue;

            public EntryHolder(View itemView) {
                super(itemView);
                mTitle = itemView.findViewById(R.id.title);
                mValue = itemView.findViewById(R.id.value);
                itemView.setOnLongClickListener((View v) -> {
                    if(isArchiveAction(getBindingAdapterPosition()))return false;
                    copyValueToClipboard(v.getContext(), mTitle.getText(), mValue.getText());
                    return true;
                });
                itemView.setOnClickListener(v -> {
                    int position=getBindingAdapterPosition();
                    if(position==RecyclerView.NO_POSITION)return;
                    if(isArchiveAction(position)) {
                        if(mNick!=null&&!mNick.isEmpty()) {
                            String network=mConnection.getIdentityArchiveNetwork();
                            mDialog.dismiss();
                            IdentityArchiveBrowser.show(mContext,network,mNick);
                        }
                        return;
                    }
                    if (mWhoisRetryAvailable && position == 0 &&
                            mNick != null && mConnection != null && mConnection.getApiInstance() != null)
                        requestData(mNick, mConnection.getApiInstance());
                });
            }

            public void bind(Pair<String, String> entry) {
                mTitle.setText(entry.first);
                mValue.setText(entry.second);
            }
        }

    }

    private class HeaderHelper {
        private View mContainer;
        private TextView mName;
        private TextView mNick;
        private TextView mUser;
        private ImageView mAvatar;
        private int mBottomMargin;
        private int mNameBottomMargin;
        private int mTargetNameBottomMargin;
        private int mMaxHeight;
        private int mMinHeight;
        private int mElevation;
        private int mCurrentCollapse;
        private boolean mAvatarLoaded;
        private boolean mCompactMode = false;

        public HeaderHelper(View itemView) {
            mContainer = itemView;
            mName = itemView.findViewById(R.id.name);
            mNick = itemView.findViewById(R.id.nick);
            mUser = itemView.findViewById(R.id.user);
            mAvatar = itemView.findViewById(R.id.avatar);
            setCompactMode(false, true);
            mElevation = mContext.getResources().getDimensionPixelSize(R.dimen.abc_action_bar_elevation_material);

            mNick.setOnLongClickListener(createLongClickListener(mContext, R.string.user_nick));
            mUser.setOnLongClickListener(createLongClickListener(mContext, R.string.server_user));
            mName.setOnLongClickListener(createLongClickListener(mContext, R.string.server_realname));
        }

        public void bind() {
            if (mHistoricalData) {
                mName.setText(mContext.getString(R.string.user_title_offline, mRealName));
                mContainer.setBackgroundResource(R.color.userOfflineColorPrimary);
            } else if (mAway) {
                mName.setText(mContext.getString(R.string.user_title_away_tiarca, mRealName));
                mContainer.setBackgroundResource(R.color.userAwayColorPrimary);
            } else {
                mName.setText(UserBottomSheetDialog.this.mRealName);
                mContainer.setBackgroundResource(R.color.colorPrimary);
            }
            mNick.setText(UserBottomSheetDialog.this.mNick);
            mUser.setText(UserBottomSheetDialog.this.mUser);
            SimosnapAvatarLoader.load(mAvatar, mConnection, mAccount, true, loaded -> {
                mAvatarLoaded = loaded;
                updateAvatarLayout(loaded && mCurrentCollapse == 0 && !mCompactMode);
            });
        }

        public void setScrollY(int y) {
            int cy = Math.min(y, mMaxHeight - mMinHeight);
            if (y == -1) {
                cy = mMaxHeight - mMinHeight;
                mNick.setVisibility(View.GONE);
                mUser.setVisibility(View.GONE);
            } else {
                mNick.setVisibility(View.VISIBLE);
                mUser.setVisibility(View.VISIBLE);
                RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) mNick.getLayoutParams();
                params.bottomMargin = mBottomMargin - y;
                mNick.setLayoutParams(params);
                params = (RelativeLayout.LayoutParams) mUser.getLayoutParams();
                params.bottomMargin = mBottomMargin - y;
                mUser.setLayoutParams(params);
            }
            mCurrentCollapse = cy;
            updateAvatarLayout(mAvatarLoaded && cy == 0 && !mCompactMode);
            ViewCompat.setElevation(mContainer, cy == (mMaxHeight - mMinHeight) ? mElevation : 0);
            RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) mName.getLayoutParams();
            params.bottomMargin = Math.max(mNameBottomMargin - cy, mTargetNameBottomMargin);
            mName.setLayoutParams(params);
            params = (RelativeLayout.LayoutParams) mContainer.getLayoutParams();
            int newH = mMaxHeight - cy;
            if (newH != params.height) {
                params.height = mMaxHeight - cy;
                mContainer.setLayoutParams(params);
            }
        }

        public void updateScrollY() {
            if (mRecyclerView == null || mRecyclerView.getChildCount() == 0) {
                setScrollY(0);
                return;
            }
            View v = mRecyclerView.getChildAt(0);
            if (mRecyclerView.getChildAdapterPosition(v) != 0) {
                setScrollY(-1);
                return;
            }
            setScrollY(mRecyclerView.getPaddingTop() - v.getTop());
        }

        private void setCompactMode(boolean compactMode, boolean force) {
            if (mCompactMode == compactMode && !force)
                return;
            mCompactMode = compactMode;
            if (compactMode) {
                mMaxHeight = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_height_compact);
                mMinHeight = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_min_height_compact);
                mBottomMargin = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_bottom_margin_compact);
                mNameBottomMargin = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_name_bottom_margin_compact);
                mTargetNameBottomMargin = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_name_bottom_margin_target_compact);
            } else {
                mMaxHeight = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_height);
                mMinHeight = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_min_height);
                mBottomMargin = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_bottom_margin);
                mNameBottomMargin = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_name_bottom_margin);
                mTargetNameBottomMargin = mContext.getResources().getDimensionPixelSize(R.dimen.dialog_bottom_user_header_name_bottom_margin_target);
            }
            RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) mContainer.getLayoutParams();
            params.height = mMaxHeight;
            mContainer.setLayoutParams(params);
            mRecyclerView.setPadding(0, mMaxHeight, 0, 0);
            ((LinearLayoutManager) mRecyclerView.getLayoutManager()).scrollToPositionWithOffset(0, 0);
            setScrollY(0);
        }

        public void setCompactMode(boolean compactMode) {
            setCompactMode(compactMode, false);
        }

        private void updateAvatarLayout(boolean show) {
            mAvatar.setVisibility(show ? View.VISIBLE : View.GONE);
        }

    }

    private static void copyValueToClipboard(Context context, CharSequence key, CharSequence value) {
        io.mrarm.irc.util.ClipboardUtils.copyPlainText(context, key, value);
        Toast.makeText(context, context.getString(R.string.user_info_copied, key),
                Toast.LENGTH_SHORT).show();
    }

    private static View.OnLongClickListener createLongClickListener(Context context, int resId) {
        return (View v) -> {
            copyValueToClipboard(context, context.getString(resId), ((TextView) v).getText());
            return true;
        };
    }

}
