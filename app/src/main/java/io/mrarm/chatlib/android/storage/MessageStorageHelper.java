package io.mrarm.chatlib.android.storage;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import io.mrarm.chatlib.dto.ChannelModeMessageInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.NickPrefixList;
import io.mrarm.chatlib.dto.TopicWhoTimeMessageInfo;

class MessageStorageHelper {

    private static final String PROP_BATCH = "batch";
    private static final String PROP_STATUS_MESSAGE = "statusMessage";
    private static final String PROP_IRC_MESSAGE_ID = "ircMessageId";
    private static final String PROP_REPLY_TO_IRC_MESSAGE_ID = "replyToIrcMessageId";
    private static final String PROP_NICKCHANGE_NEWNICK = "newNick";
    private static final String PROP_KICK_TARGET = "kickedNick";
    private static final String PROP_CHANNELMODE_ENTRIES = "entries";
    private static final String PROP_TOPICWHOTIME_SET_BY = "setBy";
    private static final String PROP_TOPICWHOTIME_SET_ON = "setOn";

    static final int TYPE_DELETED = -1;


    private static final Gson gson = new Gson();

    static MessageInfo deserializeMessage(MessageSenderInfo sender, Date date, String text,
                                                 int typeInt, String extraData) {
        MessageInfo.MessageType type = MessageInfo.MessageType.NORMAL;
        for (MessageInfo.MessageType t : MessageInfo.MessageType.values()) {
            if (t.asInt() == typeInt)
                type = t;
        }
        JsonObject o = gson.fromJson(extraData, JsonObject.class);
        // Persist account evidence, never live-observation flags.
        if(sender!=null&&o!=null) {
            String account=readOptionalString(o,"observedAccount");
            if(account!=null)sender=new MessageSenderInfo(sender.getNick(),sender.getUser(),sender.getHost(),
                    sender.getNickPrefixes(),sender.getUserUUID(),sender.isAutomated(),false,false,account);
        }
        // TODO: These should be moved to builders as well?
        if (type == MessageInfo.MessageType.NICK_CHANGE)
            return new NickChangeMessageInfo(sender, date, o.get(PROP_NICKCHANGE_NEWNICK).getAsString());
        if (type == MessageInfo.MessageType.KICK)
            return new KickMessageInfo(sender, date, o.get(PROP_KICK_TARGET).getAsString(), text);

        MessageInfo.Builder builder;
        if (type == MessageInfo.MessageType.MODE) {
            JsonArray entriesArray = o.get(PROP_CHANNELMODE_ENTRIES).getAsJsonArray();
            List<ChannelModeMessageInfo.Entry> entries = new ArrayList<>(entriesArray.size());
            for (JsonElement e : entriesArray)
                entries.add(gson.fromJson(e.getAsJsonObject(), ChannelModeMessageInfo.Entry.class));
            builder = new ChannelModeMessageInfo.Builder(sender, entries);
        } else if (type == MessageInfo.MessageType.TOPIC_WHOTIME) {
            builder = new TopicWhoTimeMessageInfo.Builder(sender,
                    deserializeSenderInfo(o.get(PROP_TOPICWHOTIME_SET_BY).getAsString(), null),
                    new Date(o.get(PROP_TOPICWHOTIME_SET_ON).getAsLong() * 1000L));
        } else {
            builder = new MessageInfo.Builder(sender, text, type);
        }
        builder.setDate(date);
        if (o != null) {
            builder.setIrcMessageId(readOptionalString(o, PROP_IRC_MESSAGE_ID));
            builder.setReplyToIrcMessageId(readOptionalString(o, PROP_REPLY_TO_IRC_MESSAGE_ID));
            String state = readOptionalString(o, "deliveryState");
            if (state != null) {
                try {
                    builder.setDelivery(MessageInfo.DeliveryState.valueOf(state),
                            readOptionalString(o, "outgoingId"), readOptionalString(o, "deliveryError"));
                } catch (IllegalArgumentException ignored) { /* Forward-compatible history. */ }
            }
        }
        if (o != null && o.has(PROP_STATUS_MESSAGE))
            builder.setStatusMessage(o.get(PROP_STATUS_MESSAGE).getAsBoolean());
        if (o != null && o.has(PROP_BATCH)) {
            // TODO: find the batch
        }
        MessageInfo result=builder.build();
        if(o!=null&&o.has("colorId"))try {result.setColorIdentityId(o.get("colorId").getAsLong());}
        catch(RuntimeException ignored) { /* Optional display metadata. */ }
        return result;
    }

    static String replyLookupNeedle(String ircId) {
        return gson.toJson(PROP_IRC_MESSAGE_ID) + ":" + gson.toJson(ircId);
    }

    private static String readOptionalString(JsonObject object, String key) {
        JsonElement element = object.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
    }

    static String serializeSenderInfo(MessageSenderInfo sender) {
        return (sender.getNickPrefixes() == null ? "" :
                sender.getNickPrefixes().toString()) + " " + sender.getNick() +
                (sender.getUser() != null ? "!" + sender.getUser() : "") +
                (sender.getHost() != null ? "@" + sender.getHost() : "");
    }

    static MessageSenderInfo deserializeSenderInfo(String serialized, UUID uuid) {
        if (serialized == null || serialized.equals(""))
            return null;
        int piof = serialized.indexOf(' ');
        String prefixes = serialized.substring(0, piof);

        String nick, user = null, host = null;
        int iof = serialized.indexOf('!', piof);
        int iof2 = serialized.indexOf('@', (iof == -1 ? piof + 1 : iof + 1));
        if (iof != -1 || iof2 != -1)
            nick = serialized.substring(piof + 1, (iof != -1 ? iof : iof2));
        else
            nick = serialized.substring(piof + 1);
        if (iof != -1)
            user = serialized.substring(iof + 1, (iof2 == -1 ? serialized.length() : iof2));
        if (iof2 != -1)
            host = serialized.substring(iof2 + 1);
        return new MessageSenderInfo(nick, user, host, prefixes.length() > 0 ? new NickPrefixList(prefixes) : null, uuid);
    }

    static String serializeExtraData(MessageInfo info) {
        JsonObject object = new JsonObject();
        if(info.getColorIdentityId()>0)object.addProperty("colorId",info.getColorIdentityId());
        if(info.getSender()!=null&&info.getSender().getObservedAccount()!=null)
            object.addProperty("observedAccount",info.getSender().getObservedAccount());
        if (info.getDeliveryState() != MessageInfo.DeliveryState.NONE) {
            object.addProperty("deliveryState", info.getDeliveryState().name());
            if (info.getOutgoingId() != null) object.addProperty("outgoingId", info.getOutgoingId());
            if (info.getDeliveryError() != null) object.addProperty("deliveryError", info.getDeliveryError());
        }
        if (info.getIrcMessageId() != null)
            object.addProperty(PROP_IRC_MESSAGE_ID, info.getIrcMessageId());
        if (info.getReplyToIrcMessageId() != null)
            object.addProperty(PROP_REPLY_TO_IRC_MESSAGE_ID, info.getReplyToIrcMessageId());
        if (info.getBatch() != null)
            object.addProperty(PROP_BATCH, info.getBatch().getUUID().toString());
        if (info.isStatusMessage())
            object.addProperty(PROP_STATUS_MESSAGE, true);
        if (info instanceof NickChangeMessageInfo) {
            NickChangeMessageInfo nickChangeMessage = ((NickChangeMessageInfo) info);
            object.addProperty(PROP_NICKCHANGE_NEWNICK, nickChangeMessage.getNewNick());
        }
        if (info instanceof ChannelModeMessageInfo) {
            ChannelModeMessageInfo modeMessage = ((ChannelModeMessageInfo) info);
            object.add(PROP_CHANNELMODE_ENTRIES, gson.toJsonTree(modeMessage.getEntries()));
        }
        if (info instanceof KickMessageInfo) {
            KickMessageInfo kickMessage = ((KickMessageInfo) info);
            object.addProperty(PROP_KICK_TARGET, kickMessage.getKickedNick());
        }
        if (info instanceof TopicWhoTimeMessageInfo) {
            TopicWhoTimeMessageInfo topicMessage = ((TopicWhoTimeMessageInfo) info);
            object.addProperty(PROP_TOPICWHOTIME_SET_BY,
                    serializeSenderInfo(topicMessage.getSetBy()));
            object.addProperty(PROP_TOPICWHOTIME_SET_ON,
                    topicMessage.getSetOnDate().getTime() / 1000L);
        }
        return gson.toJson(object);
    }


    static byte[] uuidToBytes(UUID uuid) {
        ByteBuffer b = ByteBuffer.wrap(new byte[16]);
        b.putLong(uuid.getMostSignificantBits());
        b.putLong(uuid.getLeastSignificantBits());
        return b.array();
    }

    static UUID bytesToUUID(byte[] bytes) {
        ByteBuffer b = ByteBuffer.wrap(bytes);
        return new UUID(b.getLong(), b.getLong());
    }

}
