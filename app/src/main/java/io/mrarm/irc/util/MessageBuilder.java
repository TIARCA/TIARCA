package io.mrarm.irc.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.appcompat.content.res.AppCompatResources;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.format.DateUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.ClickableSpan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.mrarm.chatlib.dto.ChannelModeMessageInfo;
import io.mrarm.chatlib.dto.HostInfoMessageInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.dto.TopicWhoTimeMessageInfo;
import io.mrarm.chatlib.dto.WhoisStatusMessageInfo;
import io.mrarm.irc.MessageFormatSettingsActivity;
import io.mrarm.irc.R;
import io.mrarm.irc.config.AutomatedSenderSettings;
import io.mrarm.irc.config.EventDisplaySettings;
import io.mrarm.irc.config.MessageFormatSettings;
import io.mrarm.irc.config.StatusMessageDisplaySettings;
import io.mrarm.irc.config.SettingsHelper;

public class MessageBuilder {

    private static MessageBuilder sInstance;

    public static final int FORMAT_SPAN_FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE | Spanned.SPAN_PRIORITY;

    public static final String SPAN_TYPE_META_FOREGROUND = "meta_foreground";
    public static final String SPAN_TYPE_META_CHIP = "meta_chip";

    private static final String DEFAULT_TIME_FORMAT = "[HH:mm.ss]";

    public static MessageBuilder getInstance(Context context) {
        if (sInstance == null || context!=null&&sInstance.mContext!=context.getApplicationContext())
            sInstance = new MessageBuilder(context.getApplicationContext());
        return sInstance;
    }

    private Context mContext;
    private SimpleDateFormat mMessageTimeFormat;
    private CharSequence mMessageFormat;
    private CharSequence mMentionMessageFormat;
    private CharSequence mActionMessageFormat;
    private CharSequence mActionMentionMessageFormat;
    private CharSequence mNoticeMessageFormat;
    private CharSequence mEventMessageFormat;
    private boolean mEventMessageShowHostname = false;
    private boolean mShowNickPrefixes;
    private boolean mMessageAvatars;
    private boolean mMessageCustomAvatars;

    public static SpannableString buildDefaultMessageFormat(Context context) {
        return MessageFormatSettingsActivity.buildPresetMessageFormat(context, 0, false, false);
    }

    public static SpannableString buildDefaultMentionMessageFormat(Context context) {
        return MessageFormatSettingsActivity.buildPresetMessageFormat(context, 0, true, false);
    }

    public static SpannableString buildDefaultActionMessageFormat(Context context) {
        return MessageFormatSettingsActivity.buildActionPresetMessageFormat(context, 0, false);
    }

    public static SpannableString buildDefaultActionMentionMessageFormat(Context context) {
        return MessageFormatSettingsActivity.buildActionPresetMessageFormat(context, 0, true);
    }

    public static SpannableString buildDefaultNoticeMessageFormat(Context context) {
        return MessageFormatSettingsActivity.buildNoticePresetMessageFormat(context, 0);
    }

    public static SpannableString buildDefaultEventMessageFormat(Context context) {
        return MessageFormatSettingsActivity.buildEventPresetMessageFormat(context, 0);
    }

    public static JsonObject spannableToJson(CharSequence text) {
        JsonObject ret = new JsonObject();
        ret.addProperty("text", text.toString());
        JsonArray a = new JsonArray();
        if (text instanceof Spannable) {
            Spannable spannable = (Spannable) text;
            for (Object span : spannable.getSpans(0, text.length(), Object.class)) {
                JsonObject o = spanToJson(span);
                if (o != null) {
                    o.addProperty("start", spannable.getSpanStart(span));
                    o.addProperty("end", spannable.getSpanEnd(span));
                    o.addProperty("flags", spannable.getSpanFlags(span));
                    a.add(o);
                }
            }
        }
        ret.add("spans", a);
        return ret;
    }

    public static SpannableString spannableFromJson(Context context, JsonObject o) {
        SpannableString spannable = new SpannableString(o.get("text").getAsString());
        for (JsonElement el : o.getAsJsonArray("spans")) {
            if (el instanceof JsonObject) {
                JsonObject obj = (JsonObject) el;
                Object span = spanFromJson(context, obj);
                if (span != null)
                    spannable.setSpan(span, obj.get("start").getAsInt(), obj.get("end").getAsInt(),
                            obj.get("flags").getAsInt());
            }
        }
        return spannable;
    }

    public static JsonObject spanToJson(Object span) {
        if (span instanceof MetaForegroundColorSpan) {
            JsonObject ret = new JsonObject();
            ret.addProperty("type", SPAN_TYPE_META_FOREGROUND);
            ret.addProperty("colorId", ((MetaForegroundColorSpan) span).getColorId());
            return ret;
        } else if (span instanceof MetaChipSpan) {
            JsonObject ret = new JsonObject();
            ret.addProperty("type", SPAN_TYPE_META_CHIP);
            ret.addProperty("chipType", ((MetaChipSpan) span).getType());
            return ret;
        }
        return SpannableStringHelper.spanToJson(span);
    }

    public static Object spanFromJson(Context context, JsonObject obj) {
        String type = obj.get("type").getAsString();
        if (type.equals(SPAN_TYPE_META_FOREGROUND))
            return new MetaForegroundColorSpan(context, obj.get("colorId").getAsInt());
        if (type.equals(SPAN_TYPE_META_CHIP))
            return new MetaChipSpan(context, obj.get("chipType").getAsInt());
        return SpannableStringHelper.spanFromJson(obj);
    }

    public MessageBuilder(Context context) {
        mContext = context.getApplicationContext();
        reloadFormats();
    }

    public void reloadFormats() {
        Context context = mContext;
        SharedPreferences mgr = DefaultPreferences.get(context);
        try {
            mMessageTimeFormat = new SimpleDateFormat(mgr.getString(
                    MessageFormatSettings.PREF_MESSAGE_TIME_FORMAT, DEFAULT_TIME_FORMAT), Locale.getDefault());
        } catch (Exception ignored) {
            mMessageTimeFormat = new SimpleDateFormat(DEFAULT_TIME_FORMAT, Locale.getDefault());
        }
        mMessageFormat = getMessageFormat(mgr, MessageFormatSettings.PREF_MESSAGE_FORMAT);
        if (mMessageFormat == null)
            mMessageFormat = buildDefaultMessageFormat(context);
        mMentionMessageFormat = getMessageFormat(mgr, MessageFormatSettings.PREF_MESSAGE_FORMAT_MENTION);
        if (mMentionMessageFormat == null)
            mMentionMessageFormat = buildDefaultMentionMessageFormat(context);
        mActionMessageFormat = getMessageFormat(mgr, MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION);
        if (mActionMessageFormat == null)
            mActionMessageFormat = buildDefaultActionMessageFormat(context);
        mActionMentionMessageFormat = getMessageFormat(mgr, MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION_MENTION);
        if (mActionMentionMessageFormat == null)
            mActionMentionMessageFormat = buildDefaultActionMentionMessageFormat(context);
        mNoticeMessageFormat = getMessageFormat(mgr, MessageFormatSettings.PREF_MESSAGE_FORMAT_NOTICE);
        if (mNoticeMessageFormat == null)
            mNoticeMessageFormat = buildDefaultNoticeMessageFormat(context);
        mEventMessageFormat = getMessageFormat(mgr, MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT);
        if (mEventMessageFormat == null)
            mEventMessageFormat = buildDefaultEventMessageFormat(context);
        mEventMessageShowHostname = mgr.getBoolean(MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT_HOSTNAME, false);
        mShowNickPrefixes = mgr.getBoolean(MessageFormatSettings.PREF_SHOW_NICK_PREFIXES, false);
        mMessageAvatars = mgr.getBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, false);
        mMessageCustomAvatars = mgr.getBoolean(MessageFormatSettings.PREF_MESSAGE_CUSTOM_AVATARS, false);
    }

    public void saveFormats() {
        SharedPreferences.Editor editor = DefaultPreferences.get(mContext).edit();
        writeFormats(editor);
        editor.apply();
    }

    public void writeFormats(SharedPreferences.Editor mgr) {
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_TIME_FORMAT, mMessageTimeFormat.toPattern());
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT, SettingsHelper.getGson().toJson(spannableToJson(mMessageFormat)));
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_MENTION, SettingsHelper.getGson().toJson(spannableToJson(mMentionMessageFormat)));
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION, SettingsHelper.getGson().toJson(spannableToJson(mActionMessageFormat)));
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_ACTION_MENTION, SettingsHelper.getGson().toJson(spannableToJson(mActionMentionMessageFormat)));
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_NOTICE, SettingsHelper.getGson().toJson(spannableToJson(mNoticeMessageFormat)));
        mgr.putString(MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT, SettingsHelper.getGson().toJson(spannableToJson(mEventMessageFormat)));
        mgr.putBoolean(MessageFormatSettings.PREF_MESSAGE_FORMAT_EVENT_HOSTNAME, mEventMessageShowHostname);
        mgr.putBoolean(MessageFormatSettings.PREF_SHOW_NICK_PREFIXES, mShowNickPrefixes);
        mgr.putBoolean(MessageFormatSettings.PREF_MESSAGE_AVATARS, mMessageAvatars);
        mgr.putBoolean(MessageFormatSettings.PREF_MESSAGE_CUSTOM_AVATARS, mMessageCustomAvatars);
    }

    private CharSequence getMessageFormat(SharedPreferences mgr, String key) {
        try {
            String s = mgr.getString(key, null);
            if (s == null)
                return null;
            JsonObject o = SettingsHelper.getGson().fromJson(s, JsonObject.class);
            return spannableFromJson(mContext, o);
        } catch (Exception ignored) {
        }
        return null;
    }

    public SimpleDateFormat getMessageTimeFormat() {
        return mMessageTimeFormat;
    }

    public void setMessageTimeFormat(String format) {
        mMessageTimeFormat = new SimpleDateFormat(format, Locale.getDefault());
    }

    /** @deprecated Timestamp width is automatic when the clock is rendered on the left. */
    @Deprecated
    public boolean isMessageTimeFixedWidth() {
        return true;
    }

    /** @deprecated Timestamp width is automatic; this method is retained as a no-op shim. */
    @Deprecated
    public void setMessageTimeFixedWidth(boolean fixedWidth) {
        // No-op for source compatibility with older settings code.
    }

    public CharSequence getMessageFormat() {
        return mMessageFormat;
    }

    public void setMessageFormat(CharSequence format) {
        mMessageFormat = format;
    }

    public CharSequence getMentionMessageFormat() {
        return mMentionMessageFormat;
    }

    public void setMentionMessageFormat(CharSequence format) {
        mMentionMessageFormat = format;
    }

    public CharSequence getActionMessageFormat() {
        return mActionMessageFormat;
    }

    public void setActionMessageFormat(CharSequence format) {
        mActionMessageFormat = format;
    }

    public CharSequence getActionMentionMessageFormat() {
        return mActionMentionMessageFormat;
    }

    public void setActionMentionMessageFormat(CharSequence format) {
        mActionMentionMessageFormat = format;
    }

    public CharSequence getNoticeMessageFormat() {
        return mNoticeMessageFormat;
    }

    public void setNoticeMessageFormat(CharSequence format) {
        mNoticeMessageFormat = format;
    }

    public CharSequence getEventMessageFormat() {
        return mEventMessageFormat;
    }

    public void setEventMessageFormat(CharSequence format) {
        mEventMessageFormat = format;
    }

    public boolean getEventMessageShowHostname() {
        return mEventMessageShowHostname;
    }

    public void setEventMessageShowHostname(boolean enabled) {
        mEventMessageShowHostname = enabled;
    }

    public boolean getShowNickPrefixes() { return mShowNickPrefixes; }

    public void setShowNickPrefixes(boolean enabled) { mShowNickPrefixes = enabled; }

    public boolean getMessageAvatars() { return mMessageAvatars; }

    public void setMessageAvatars(boolean enabled) { mMessageAvatars = enabled; }

    public boolean getMessageCustomAvatars() { return mMessageCustomAvatars; }

    public void setMessageCustomAvatars(boolean enabled) { mMessageCustomAvatars = enabled; }

    public CharSequence createTimestamp(Date date, boolean addDefaultColorSpan) {
        String ds = getMessageTimeFormat().format(date);
        if (!addDefaultColorSpan)
            return ds;
        SpannableString ret = new SpannableString(ds);
        ret.setSpan(new ForegroundColorSpan(ContextCompat.getColor(mContext,
                R.color.messageTimestamp)), 0, ret.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ret;
    }

    /** Marks the event clock without relying on colors that may also appear in IRC text. */
    public static final class ServerTimestampSpan extends ForegroundColorSpan {
        private ServerTimestampSpan(int color) {
            super(color);
        }
    }

    public CharSequence createServerTimestamp(Date date) {
        SpannableString time = new SpannableString(
                new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(date));
        time.setSpan(new ServerTimestampSpan(IRCColorUtils.getTimestampTextColor(mContext)),
                0, time.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        time.setSpan(new RelativeSizeSpan(0.82f), 0, time.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return time;
    }

    public CharSequence buildDisconnectWarning(Date date) {
        return buildDisconnectWarning(createTimestamp(date, true));
    }

    public CharSequence buildServerDisconnectWarning(Date date) {
        return buildDisconnectWarning(createServerTimestamp(date));
    }

    private CharSequence buildDisconnectWarning(CharSequence timestamp) {
        ColoredTextBuilder builder = new ColoredTextBuilder();
        builder.append(timestamp);
        builder.append(" Disconnected", new ForegroundColorSpan(
                ContextCompat.getColor(mContext, R.color.messageDisconnected)));
        return builder.getSpannable();
    }

    private CharSequence buildColoredMessage(CharSequence msg, int color, boolean priority) {
        SpannableString spannable = new SpannableString(msg);
        spannable.setSpan(new ForegroundColorSpan(color), 0, msg.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE | (priority ? Spanned.SPAN_PRIORITY : 0));
        return spannable;
    }

    private CharSequence buildColoredNick(String nick) {
        return buildColoredMessage(nick, IRCColorUtils.getNickColor(mContext, nick), false);
    }

    private CharSequence buildClickableColoredNick(String nick, NickClickSpanFactory clickSpanFactory) {
        CharSequence coloredNick = buildColoredNick(nick);
        if (clickSpanFactory == null || nick == null || nick.isEmpty())
            return coloredNick;
        ClickableSpan clickSpan = getNickClickSpan(nick, clickSpanFactory);
        if (clickSpan == null)
            return coloredNick;
        SpannableString clickableNick = new SpannableString(coloredNick);
        clickableNick.setSpan(clickSpan, 0, nick.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return clickableNick;
    }

    /** Use the first (highest-ranked) IRC PREFIX symbol, never infer privileges. */
    static String getNickPrefix(NickWithPrefix sender) {
        return sender != null && sender.getNickPrefixes() != null
                && sender.getNickPrefixes().length() > 0
                ? String.valueOf(sender.getNickPrefixes().get(0)) : "";
    }

    private CharSequence buildClickableColoredNickWithPrefix(MessageSenderInfo sender,
                                                              NickClickSpanFactory factory) {
        if (sender == null) return "";
        CharSequence nick = buildClickableColoredNick(sender.getNick(), factory);
        if (!mShowNickPrefixes) return nick;
        String prefix = getNickPrefix(sender);
        if (prefix.isEmpty()) return nick;
        SpannableStringBuilder combined = new SpannableStringBuilder(prefix);
        combined.append(nick);
        return combined;
    }

    private CharSequence buildColoredNickWithHostname(MessageSenderInfo sender) {
        return buildColoredNickWithHostname(sender, null);
    }

    private CharSequence buildColoredNickWithHostname(MessageSenderInfo sender,
                                                       NickClickSpanFactory clickSpanFactory) {
        if (!mEventMessageShowHostname || sender == null)
            return buildClickableColoredNickWithPrefix(sender, clickSpanFactory);

        String nick = sender.getNick();
        String prefix = mShowNickPrefixes ? getNickPrefix(sender) : "";
        int color = IRCColorUtils.getNickColor(mContext, nick);
        SpannableString spannable = new SpannableString(prefix + nick +
                (sender.getUser() != null ? "!" + sender.getUser() : "") +
                (sender.getHost() != null ? "@" + sender.getHost() : ""));
        spannable.setSpan(new ForegroundColorSpan(color), 0, prefix.length() + nick.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ClickableSpan clickSpan = getNickClickSpan(nick, clickSpanFactory);
        if (clickSpan != null)
            spannable.setSpan(clickSpan, prefix.length(), prefix.length() + nick.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return spannable;
    }

    /** Only the rendered text receives (ops); the original IRC message stays untouched. */
    private CharSequence getChatMessageBody(MessageInfo message) {
        CharSequence formatted = VisualEmoticonFormatter.decorate(LinkHelper.addLinks(
                IRCColorUtils.getFormattedString(mContext, message.getMessage())));
        if (!message.isStatusMessage() || !StatusMessageDisplaySettings.showPrefix(mContext))
            return formatted;
        return new SpannableStringBuilder("(ops) ").append(formatted);
    }

    public CharSequence buildMessage(MessageInfo message) {
        return buildMessage(message, (ClickableSpan) null);
    }

    public CharSequence buildMessage(MessageInfo message, ClickableSpan senderClickSpan) {
        return buildMessage(message, senderClickSpan, null);
    }

    public CharSequence buildMessage(MessageInfo message, NickClickSpanFactory clickSpanFactory) {
        String senderNick = message.getSender() == null ? null : message.getSender().getNick();
        return buildMessage(message, getNickClickSpan(senderNick, clickSpanFactory), clickSpanFactory);
    }

    private CharSequence buildMessage(MessageInfo message, ClickableSpan senderClickSpan,
                                      NickClickSpanFactory clickSpanFactory) {
        String senderNick = message.getSender() == null ? null : message.getSender().getNick();
        switch (message.getType()) {
            case NORMAL:
                return processFormat(mMessageFormat, message.getDate(), message.getSender(),
                        getChatMessageBody(message),
                        senderClickSpan);
            case NOTICE:
                return processFormat(mNoticeMessageFormat, message.getDate(), message.getSender(),
                        getChatMessageBody(message),
                        senderClickSpan);
            case ME:
                return processFormat(mActionMessageFormat, message.getDate(), message.getSender(),
                        getChatMessageBody(message),
                        senderClickSpan);
            case JOIN: {
                CharSequence event = SpannableStringHelper.getText(mContext, R.string.message_join,
                        buildColoredNickWithHostname(message.getSender(), clickSpanFactory));
                if (isNeutralEventEnabled(EventDisplaySettings.PREF_MONOCHROME_JOIN_PART))
                    event = makeEventNeutral(event, true);
                return processFormat(mEventMessageFormat, message.getDate(), null, event);
            }
            case PART: {
                CharSequence event = SpannableStringHelper.getText(mContext,
                        message.getMessage() == null ? R.string.message_part_no_message : R.string.message_part,
                        buildColoredNickWithHostname(message.getSender(), clickSpanFactory),
                        message.getMessage());
                if (isNeutralEventEnabled(EventDisplaySettings.PREF_MONOCHROME_JOIN_PART))
                    event = makeEventNeutral(event, true);
                return processFormat(mEventMessageFormat, message.getDate(), null, event);
            }
            case KICK: {
                String kickedNick = ((KickMessageInfo) message).getKickedNick();
                CharSequence event = SpannableStringHelper.getText(mContext,
                        R.string.message_kick,
                        buildClickableColoredNickWithPrefix(message.getSender(), clickSpanFactory),
                        buildClickableColoredNick(kickedNick, clickSpanFactory),
                        message.getMessage());
                if (isNeutralEventEnabled(EventDisplaySettings.PREF_MONOCHROME_KICK))
                    event = makeEventNeutral(event, true);
                return processFormat(mEventMessageFormat, message.getDate(), null, event);
            }
            case QUIT: {
                CharSequence event = SpannableStringHelper.getText(mContext,
                        message.getMessage() == null || message.getMessage().isEmpty()
                                ? R.string.message_quit_no_message : R.string.message_quit,
                        buildColoredNickWithHostname(message.getSender(), clickSpanFactory),
                        message.getMessage());
                if (isNeutralEventEnabled(EventDisplaySettings.PREF_MONOCHROME_QUIT))
                    event = makeEventNeutral(event, true);
                return processFormat(mEventMessageFormat, message.getDate(), null, event);
            }
            case PRIVATE_PRESENCE_OFFLINE: {
                CharSequence event = SpannableStringHelper.getText(mContext,
                        R.string.message_pvt_offline,
                        buildColoredNickWithHostname(message.getSender(), clickSpanFactory));
                if (isNeutralEventEnabled(EventDisplaySettings.PREF_MONOCHROME_QUIT))
                    event = makeEventNeutral(event, true);
                return processFormat(mEventMessageFormat, message.getDate(), null, event);
            }
            case NICK_CHANGE: {
                String newNick = ((NickChangeMessageInfo) message).getNewNick();
                SpannableStringBuilder ssb = (SpannableStringBuilder)
                        SpannableStringHelper.getText(mContext, R.string.message_nick_change,
                                buildClickableColoredNickWithPrefix(message.getSender(), clickSpanFactory),
                                buildClickableColoredNick(newNick, clickSpanFactory));
                return processFormat(mEventMessageFormat, message.getDate(), null,
                        ssb);
            }
            case MODE: {
                CharSequence event = buildModeMessage(message.getSender(),
                        ((ChannelModeMessageInfo) message).getEntries(), clickSpanFactory);
                if (isNeutralEventEnabled(EventDisplaySettings.PREF_MONOCHROME_MODE))
                    event = makeEventNeutral(event, true);
                return processFormat(mEventMessageFormat, message.getDate(), null, event);
            }
            case TOPIC: {
                if (message.getMessage() == null)
                    return processFormat(mEventMessageFormat, message.getDate(), null,
                            SpannableStringHelper.getText(mContext, R.string.message_topic_none));
                CharSequence topicText = buildColoredMessage(LinkHelper.addLinks(
                        IRCColorUtils.getFormattedString(mContext, message.getMessage())),
                        IRCColorUtils.getTopicTextColor(mContext), true);
                if (message.getSender() == null)
                    return processFormat(mEventMessageFormat, message.getDate(), null,
                            SpannableStringHelper.getText(mContext, R.string.message_topic, topicText));
                return processFormat(mEventMessageFormat, message.getDate(), null,
                        SpannableStringHelper.getText(mContext, R.string.message_topic_by,
                                topicText, buildClickableColoredNickWithPrefix(message.getSender(),
                                        clickSpanFactory)));
            }
            case TOPIC_WHOTIME: {
                TopicWhoTimeMessageInfo topicMessage = (TopicWhoTimeMessageInfo) message;
                String topicSetOnStr = DateUtils.formatDateTime(mContext,
                        topicMessage.getSetOnDate().getTime(),
                        DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME);
                return processFormat(mEventMessageFormat, message.getDate(), null,
                        SpannableStringHelper.getText(mContext, R.string.message_topic_whotime,
                                buildClickableColoredNickWithPrefix(topicMessage.getSetBy(),
                                        clickSpanFactory),
                                topicSetOnStr));
            }
            case DISCONNECT_WARNING:
                return buildDisconnectWarning(message.getDate());
        }
        return "";
    }

    public CharSequence buildMessageWithMention(MessageInfo message) {
        return buildMessageWithMention(message, (ClickableSpan) null);
    }

    public CharSequence buildMessageWithMention(MessageInfo message, ClickableSpan senderClickSpan) {
        return buildMessageWithMention(message, senderClickSpan, null);
    }

    public CharSequence buildMessageWithMention(MessageInfo message,
                                                 NickClickSpanFactory clickSpanFactory) {
        String senderNick = message.getSender() == null ? null : message.getSender().getNick();
        return buildMessageWithMention(message, getNickClickSpan(senderNick, clickSpanFactory),
                clickSpanFactory);
    }

    private CharSequence buildMessageWithMention(MessageInfo message, ClickableSpan senderClickSpan,
                                                  NickClickSpanFactory clickSpanFactory) {
        switch (message.getType()) {
            case NORMAL:
                return processFormat(mMentionMessageFormat, message.getDate(), message.getSender(),
                        getChatMessageBody(message),
                        senderClickSpan);
            case ME:
                return processFormat(mActionMentionMessageFormat, message.getDate(), message.getSender(),
                        getChatMessageBody(message),
                        senderClickSpan);
        }
        return buildMessage(message, senderClickSpan, clickSpanFactory);
    }

    public CharSequence buildStatusMessage(StatusMessageInfo message) {
        return buildStatusMessage(message, null);
    }

    public CharSequence buildStatusMessage(StatusMessageInfo message,
                                           ClickableSpan senderClickSpan) {
        CharSequence text;
        String sender = message.getSender();
        if (message.getType() == StatusMessageInfo.MessageType.CONNECTION_EVENT) {
            SpannableStringBuilder result = new SpannableStringBuilder(createServerTimestamp(message.getDate()));
            result.append(" ").append(message.getMessage());
            return result;
        }
        if (message.getType() == StatusMessageInfo.MessageType.HOST_INFO) {
            HostInfoMessageInfo hostInfo = (HostInfoMessageInfo) message;
            SpannableString str = new SpannableString(mContext.getString(
                    R.string.message_host_info, hostInfo.getServerName(), hostInfo.getVersion(),
                    hostInfo.getUserModes(), hostInfo.getChannelModes()));
            str.setSpan(new ForegroundColorSpan(IRCColorUtils.getStatusTextColor(mContext)),
                    0, str.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            text = str;
        } else if (message.getType() == StatusMessageInfo.MessageType.UNHANDLED_MESSAGE) {
            String msg = message.getMessage();
            if (msg.length() >= 1 && msg.charAt(0) == '@') {
                int i = msg.indexOf(' ');
                if (i != -1)
                    msg = msg.substring(i + 1);
            }
            if (msg.length() >= 1 && msg.charAt(0) == ':') {
                int i = msg.indexOf(' ');
                if (i != -1) {
                    sender = msg.substring(0, i);
                    msg = msg.substring(i + 1);
                }
            }
            text = IRCColorUtils.getFormattedString(mContext, msg);
        } else if (message.getType() == StatusMessageInfo.MessageType.MOTD) {
            SpannableString str = new SpannableString(mContext.getString(R.string.message_motd));
            str.setSpan(new ForegroundColorSpan(ContextCompat.getColor(mContext,
                    R.color.motdColor)), 0, str.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            text = str;
        } else if (message.getType() == StatusMessageInfo.MessageType.CTCP_PING) {
            text = mContext.getString(R.string.message_ctcp_ping);
        } else if (message.getType() == StatusMessageInfo.MessageType.CTCP_VERSION) {
            text = mContext.getString(R.string.message_ctcp_version);
        } else if (message.getType() == StatusMessageInfo.MessageType.WHOIS) {
            SpannableString str = new SpannableString(mContext.getString(R.string.message_whois,
                    ((WhoisStatusMessageInfo) message).getWhoisInfo().getNick()));
            str.setSpan(new ForegroundColorSpan(ContextCompat.getColor(mContext,
                    R.color.motdColor)), 0, str.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            text = str;
        } else {
            text = IRCColorUtils.getFormattedString(mContext, message.getMessage());
        }
        // Server diagnostics have a fixed, compact format, independent of chat presets.
        SpannableStringBuilder result = new SpannableStringBuilder(createServerTimestamp(message.getDate()));
        result.append(" ");
        if (sender != null && !sender.isEmpty()) {
            int start = result.length();
            result.append(sender);
            result.setSpan(new ForegroundColorSpan(IRCColorUtils.getStatusTextColor(mContext)),
                    start, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            result.setSpan(new StyleSpan(Typeface.BOLD), start, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (senderClickSpan != null)
                result.setSpan(senderClickSpan, start, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            result.append(":\n");
        }
        result.append(LinkHelper.addLinks(text));
        return result;
    }

    private CharSequence buildModeMessage(MessageSenderInfo sender,
                                          List<ChannelModeMessageInfo.Entry> list,
                                          NickClickSpanFactory clickSpanFactory) {
        Map<String, Set<Character>> addNickModes = new HashMap<>();
        Map<String, Set<Character>> removeNickModes = new HashMap<>();
        Set<Character> flagModes = new HashSet<>();
        Set<Character> unsetModes = new HashSet<>();
        Map<Character, Set<String>> valueModes = new HashMap<>();
        Map<Character, Set<String>> removeValueModes = new HashMap<>();

        for (ChannelModeMessageInfo.Entry entry : list) {
            if (entry.getType() == ChannelModeMessageInfo.EntryType.NICK_FLAG) {
                Set<Character> setAdd = addNickModes.get(entry.getParam());
                Set<Character> setRem = removeNickModes.get(entry.getParam());
                if (entry.isRemoved()) {
                    if (setRem == null) {
                        setRem = new HashSet<>();
                        removeNickModes.put(entry.getParam(), setRem);
                    }
                    setRem.add(entry.getMode());
                    if (setAdd != null)
                        setAdd.remove(entry.getMode());
                } else {
                    if (setAdd == null) {
                        setAdd = new HashSet<>();
                        addNickModes.put(entry.getParam(), setAdd);
                    }
                    setAdd.add(entry.getMode());
                    if (setRem != null)
                        setRem.remove(entry.getMode());
                }
            } else if (entry.getType() == ChannelModeMessageInfo.EntryType.FLAG) {
                if (entry.isRemoved()) {
                    unsetModes.add(entry.getMode());
                    flagModes.remove(entry.getMode());
                } else {
                    flagModes.add(entry.getMode());
                    unsetModes.remove(entry.getMode());
                }
            } else {
                if (entry.isRemoved()) {
                    if (entry.getType() == ChannelModeMessageInfo.EntryType.VALUE_EXACT_UNSET ||
                            entry.getType() == ChannelModeMessageInfo.EntryType.LIST) {
                        if (!removeValueModes.containsKey(entry.getMode()))
                            removeValueModes.put(entry.getMode(), new HashSet<>());
                        removeValueModes.get(entry.getMode()).add(entry.getParam());
                        if (valueModes.containsKey(entry.getMode()))
                            valueModes.get(entry.getMode()).remove(entry.getParam());
                    } else {
                        unsetModes.add(entry.getMode());
                        valueModes.remove(entry.getMode());
                    }
                } else {
                    if (!valueModes.containsKey(entry.getMode()))
                        valueModes.put(entry.getMode(), new HashSet<>());
                    valueModes.get(entry.getMode()).add(entry.getParam());
                    unsetModes.remove(entry.getMode());
                    removeValueModes.remove(entry.getMode());
                }
            }
        }

        SpannableStringBuilder msg = new SpannableStringBuilder();
        if (flagModes.size() > 0 || valueModes.size() > 0) {
            SpannableStringBuilder setBuilder = new SpannableStringBuilder();
            if (flagModes.size() > 0)
                setBuilder.append(SpannableStringHelper.format(mContext.getResources().getQuantityString(R.plurals.message_mode_channel, flagModes.size()), setToString(flagModes)));
            buildValueModeList(setBuilder, valueModes);
            if (setBuilder.length() > 0)
                appendDelim(msg, SpannableStringHelper.getText(mContext, R.string.message_mode_set, setBuilder));
        }
        if (unsetModes.size() > 0 || removeValueModes.size() > 0) {
            SpannableStringBuilder setBuilder = new SpannableStringBuilder();
            if (unsetModes.size() > 0)
                setBuilder.append(SpannableStringHelper.format(mContext.getResources().getQuantityString(R.plurals.message_mode_channel, unsetModes.size()), setToString(unsetModes)));
            buildValueModeList(setBuilder, removeValueModes);
            if (setBuilder.length() > 0)
                appendDelim(msg, SpannableStringHelper.getText(mContext, R.string.message_mode_unset, setBuilder));
        }
        if (addNickModes.size() > 0) {
            SpannableStringBuilder setBuilder = new SpannableStringBuilder();
            for (Map.Entry<String, Set<Character>> entry : addNickModes.entrySet()) {
                if (entry.getValue().size() > 0)
                    appendDelim(setBuilder, SpannableStringHelper.getText(mContext,
                            R.string.message_mode_gave_to, buildNickModeList(entry.getValue()),
                            buildClickableColoredNick(entry.getKey(), clickSpanFactory)));
            }
            if (setBuilder.length() > 0)
                appendDelim(msg, SpannableStringHelper.getText(mContext, R.string.message_mode_gave, setBuilder));
        }
        if (removeNickModes.size() > 0) {
            SpannableStringBuilder setBuilder = new SpannableStringBuilder();
            for (Map.Entry<String, Set<Character>> entry : removeNickModes.entrySet()) {
                if (entry.getValue().size() > 0)
                    appendDelim(setBuilder, SpannableStringHelper.getText(mContext,
                            R.string.message_mode_removed_from, buildNickModeList(entry.getValue()),
                            buildClickableColoredNick(entry.getKey(), clickSpanFactory)));
            }
            if (setBuilder.length() > 0)
                appendDelim(msg, SpannableStringHelper.getText(mContext, R.string.message_mode_removed, setBuilder));
        }
        return SpannableStringHelper.getText(mContext, R.string.message_mode,
                buildClickableColoredNickWithPrefix(sender, clickSpanFactory), msg);
    }

    private boolean isNeutralEventEnabled(String preference) {
        return DefaultPreferences.get(mContext).getBoolean(preference, false);
    }

    private CharSequence makeEventNeutral(CharSequence message, boolean boldParticipants) {
        SpannableStringBuilder neutral = new SpannableStringBuilder(message);

        // Removing event-local foreground spans lets the normal event/status color show through.
        for (ForegroundColorSpan span : neutral.getSpans(0, neutral.length(),
                ForegroundColorSpan.class)) {
            neutral.removeSpan(span);
        }

        if (boldParticipants) {
            for (ClickableSpan span : neutral.getSpans(0, neutral.length(), ClickableSpan.class)) {
                int start = neutral.getSpanStart(span);
                int end = neutral.getSpanEnd(span);
                if (start >= 0 && end > start)
                    neutral.setSpan(new StyleSpan(Typeface.BOLD), start, end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return neutral;
    }

    private ClickableSpan getNickClickSpan(String nick, NickClickSpanFactory clickSpanFactory) {
        if (clickSpanFactory == null || nick == null || nick.isEmpty())
            return null;
        return clickSpanFactory.create(nick);
    }

    private String setToString(Set<Character> s) {
        StringBuilder builder = new StringBuilder(s.size());
        for (char c : s)
            builder.append(c);
        return builder.toString();
    }

    private void buildValueModeList(SpannableStringBuilder builder, Map<Character, Set<String>> modes) {
        for (Map.Entry<Character, Set<String>> mode : modes.entrySet()) {
            for (String val : mode.getValue()) {
                if (mode.getKey() == 'b')
                    appendDelim(builder, SpannableStringHelper.getText(mContext, R.string.message_mode_channel_ban, buildColoredMessage(val, IRCColorUtils.getBanMaskColor(mContext), false)));
                else
                    appendDelim(builder, SpannableStringHelper.getText(mContext, R.string.message_mode_channel_value, String.valueOf(mode.getKey()), val));
            }
        }
    }

    private SpannableStringBuilder buildNickModeList(Set<Character> s) {
        ColoredTextBuilder b = new ColoredTextBuilder();
        int l = s.size();
        for (char c : s) {
            switch (c) {
                case 'v':
                    b.append(mContext.getString(R.string.message_mode_nick_voice), new ForegroundColorSpan(IRCColorUtils.getColorById(mContext, IRCColorUtils.COLOR_MEMBER_VOICE)));
                    break;
                case 'h':
                    b.append(mContext.getString(R.string.message_mode_nick_half_op), new ForegroundColorSpan(IRCColorUtils.getColorById(mContext, IRCColorUtils.COLOR_MEMBER_HALF_OP)));
                    break;
                case 'o':
                    b.append(mContext.getString(R.string.message_mode_nick_op), new ForegroundColorSpan(IRCColorUtils.getColorById(mContext, IRCColorUtils.COLOR_MEMBER_OP)));
                    break;
                case 'a':
                    b.append(mContext.getString(R.string.message_mode_nick_admin), new ForegroundColorSpan(IRCColorUtils.getColorById(mContext, IRCColorUtils.COLOR_MEMBER_ADMIN)));
                    break;
                case 'q':
                    b.append(mContext.getString(R.string.message_mode_nick_owner), new ForegroundColorSpan(IRCColorUtils.getColorById(mContext, IRCColorUtils.COLOR_MEMBER_OWNER)));
                    break;
                default:
                    b.append("'" + c + "'");
            }

            --l;
            if (l == s.size() - 1 && l > 0)
                b.append(mContext.getString(R.string.text_and));
            else if (l > 0)
                b.append(mContext.getString(R.string.text_comma));
        }
        return b.getSpannable();
    }

    private void appendDelim(SpannableStringBuilder builder, CharSequence seq) {
        if (builder.length() > 0)
            builder.append(mContext.getString(R.string.text_comma));
        builder.append(seq);
    }

    private CharSequence processFormat(CharSequence format, Date date, NickWithPrefix sender,
                                       CharSequence message) {
        return processFormat(format, date, sender, message, null);
    }

    private CharSequence processFormat(CharSequence format, Date date, NickWithPrefix sender,
                                       CharSequence message, ClickableSpan senderClickSpan) {
        int nickColor = sender == null || sender.getNick() == null ? 0 :
                IRCColorUtils.getNickColor(mContext, sender.getNick());
        return processFormat(format, date, sender, nickColor, message, senderClickSpan);
    }

    private CharSequence processFormat(CharSequence format, Date date, NickWithPrefix sender,
                                       int senderColor, CharSequence message) {
        return processFormat(format, date, sender, senderColor, message, null);
    }

    private CharSequence processFormat(CharSequence format, Date date, NickWithPrefix sender,
                                       int senderColor, CharSequence message,
                                       ClickableSpan senderClickSpan) {
        if (sender instanceof MessageSenderInfo && ((MessageSenderInfo) sender).isAutomated() &&
                DefaultPreferences.get(mContext).getBoolean(
                        AutomatedSenderSettings.PREF_MONOCHROME_BOTS, false)) {
            int background = StyledAttributesHelper.getColor(
                    mContext, android.R.attr.colorBackground, Color.BLACK);
            int monochrome = ColorUtils.calculateLuminance(background) < 0.5 ?
                    Color.WHITE : Color.BLACK;
            senderColor = monochrome;
            message = buildColoredMessage(message, monochrome, true);
        }
        SpannableStringBuilder builder = new SpannableStringBuilder(format);
        boolean hasExplicitPrefixChip = false;
        for (MetaChipSpan chip : builder.getSpans(0, builder.length(), MetaChipSpan.class)) {
            if (chip.mType == MetaChipSpan.TYPE_SENDER_PREFIX) {
                hasExplicitPrefixChip = true;
                break;
            }
        }
        for (MetaChipSpan span : builder.getSpans(0, builder.length(), MetaChipSpan.class)) {
            CharSequence replacement = null;
            if (span.mType == MetaChipSpan.TYPE_SENDER) {
                String nick = sender != null && sender.getNick() != null ? sender.getNick() : "";
                SpannableStringBuilder formattedNick = new SpannableStringBuilder();
                if (mShowNickPrefixes && !hasExplicitPrefixChip)
                    formattedNick.append(getNickPrefix(sender));
                int nickStart = formattedNick.length();
                formattedNick.append(nick);
                if (senderClickSpan != null && !nick.isEmpty())
                    formattedNick.setSpan(senderClickSpan, nickStart, formattedNick.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                replacement = formattedNick;
            } else if (span.mType == MetaChipSpan.TYPE_SENDER_PREFIX) {
                replacement = getNickPrefix(sender);
            } else if (span.mType == MetaChipSpan.TYPE_MESSAGE) {
                replacement = message;
            } else if (span.mType == MetaChipSpan.TYPE_TIME) {
                replacement = createTimestamp(date, false);
            } else if (span.mType == MetaChipSpan.TYPE_WRAP_ANCHOR) {
                replacement = new SpannableString("");
                AlignToPointSpan.Anchor anchor = new AlignToPointSpan.Anchor();
                ((Spannable) replacement).setSpan(anchor, 0, 0, Spannable.SPAN_POINT_POINT);
                builder.setSpan(new AlignToPointSpan(anchor), 0, builder.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            }
            if (replacement != null)
                builder.replace(builder.getSpanStart(span), builder.getSpanEnd(span), replacement);
            builder.removeSpan(span);
        }
        for (MetaForegroundColorSpan span : builder.getSpans(0, builder.length(), MetaForegroundColorSpan.class)) {
            int color = MetaForegroundColorSpan.resolveColor(mContext, span.getColorId());
            if (span.getColorId() == MetaForegroundColorSpan.COLOR_SENDER)
                color = senderColor;
            builder.setSpan(new ForegroundColorSpan(color), builder.getSpanStart(span),
                    builder.getSpanEnd(span), builder.getSpanFlags(span));
            builder.removeSpan(span);
        }
        return new SpannableString(builder);
    }

    public interface NickClickSpanFactory {
        ClickableSpan create(String nick);
    }

    public static class MetaChipSpan extends SimpleChipSpan {

        public static final int TYPE_SENDER = 0;
        public static final int TYPE_MESSAGE = 1;
        public static final int TYPE_TIME = 2;
        public static final int TYPE_WRAP_ANCHOR = 3;
        public static final int TYPE_SENDER_PREFIX = 4;

        public static String getTextFor(Context context, int type) {
            String text = null;
            if (type == TYPE_SENDER)
                text = context.getString(R.string.message_format_sender);
            else if (type == TYPE_MESSAGE)
                text = context.getString(R.string.message_format_message);
            else if (type == TYPE_TIME)
                text = context.getString(R.string.message_format_time);
            else if (type == TYPE_SENDER_PREFIX)
                text = context.getString(R.string.message_format_sender_prefix);
            return text;
        }

        public static Drawable getDrawableFor(Context ctx, int type) {
            Drawable drawable = null;
            if (type == TYPE_WRAP_ANCHOR)
                drawable = AppCompatResources.getDrawable(ctx, R.drawable.ic_format_indent);
            if (drawable != null)
                DrawableCompat.setTint(drawable.mutate(),
                        StyledAttributesHelper.getColor(ctx, R.attr.iconColor, 0));
            return drawable;
        }

        private int mType;

        public MetaChipSpan(Context context, int type) {
            super(context, getTextFor(context, type), getDrawableFor(context, type), true);
            mType = type;
        }

        public int getType() {
            return mType;
        }

    }

    public static class MetaForegroundColorSpan extends ForegroundColorSpan {

        public static final int COLOR_SENDER = -1;
        public static final int COLOR_TIMESTAMP = -2;
        public static final int COLOR_STATUS = -3;

        private int mColorId;

        public static int resolveColor(Context context, int colorId) {
            if (colorId == COLOR_SENDER)
                return IRCColorUtils.getSenderFallbackColor(context);
            if (colorId == COLOR_TIMESTAMP)
                return IRCColorUtils.getTimestampTextColor(context);
            if (colorId == COLOR_STATUS)
                return IRCColorUtils.getStatusTextColor(context);
            return IRCColorUtils.getIrcColor(context, colorId);
        }

        public MetaForegroundColorSpan(Context context, int colorId) {
            super(resolveColor(context, colorId));
            mColorId = colorId;
        }

        public int getColorId() {
            return mColorId;
        }

    }

}
