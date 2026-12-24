package io.mrarm.chatlib.dto;

import java.util.Date;

public class MessageInfo {

    public enum MessageType {
        NORMAL(0), NOTICE(1), ME(2), JOIN(3), PART(4), QUIT(5), NICK_CHANGE(6), MODE(7), TOPIC(8), TOPIC_WHOTIME(10),
        KICK(9),
        DISCONNECT_WARNING(100), PRIVATE_PRESENCE_OFFLINE(101);

        private final int intValue;
        MessageType(int i) {
            intValue = i;
        }

        public int asInt() {
            return intValue;
        }
    }

    private MessageSenderInfo sender;
    private Date date;
    private String message;
    private MessageType type;
    private BatchInfo batch;
    private String ircMessageId;
    private String replyToIrcMessageId;
    /** True when this message was sent to an IRC STATUSMSG target (e.g. @#channel). */
    private boolean statusMessage;
    public enum DeliveryState { NONE, PENDING, CONFIRMED, FAILED, UNCONFIRMED }
    private DeliveryState deliveryState = DeliveryState.NONE;
    private String outgoingId;
    private String deliveryError;
    private transient MessageId storageId;
    // Display snapshot only; never used for identity or history authorization.
    private long colorIdentityId;
    public long getColorIdentityId() { return colorIdentityId; }
    public void setColorIdentityId(long id) { colorIdentityId = Math.max(0,id); }

    public DeliveryState getDeliveryState() { return deliveryState; }
    public String getOutgoingId() { return outgoingId; }
    public String getDeliveryError() { return deliveryError; }
    public MessageId getStorageId() { return storageId; }
    public void setStorageId(MessageId id) { storageId = id; }

    /** Return a replacement, preserving reply metadata. */
    public MessageInfo withDelivery(DeliveryState state, String id, String error) {
        return withDelivery(state,id,error,sender);
    }
    public MessageInfo withDelivery(DeliveryState state,String id,String error,MessageSenderInfo source){
        Builder builder=new Builder(source,message,type);
        builder.setDate(date);
        builder.setBatch(batch);
        builder.setIrcMessageId(ircMessageId);
        builder.setReplyToIrcMessageId(replyToIrcMessageId);
        builder.setStatusMessage(statusMessage);
        builder.setDelivery(state, id, error);
        MessageInfo result = builder.build();
        result.setStorageId(storageId);
        result.setColorIdentityId(colorIdentityId);
        return result;
    }

    public MessageInfo(MessageSenderInfo sender, Date date, String message, MessageType type) {
        this.sender = sender;
        this.date = date;
        this.message = message;
        this.type = type;
    }

    public MessageSenderInfo getSender() {
        return sender;
    }

    public Date getDate() {
        return date;
    }

    public String getMessage() {
        return message;
    }

    public boolean isChatMessage() {
        return type==MessageType.NORMAL||type==MessageType.ME||type==MessageType.NOTICE;
    }

    public MessageType getType() {
        return type;
    }

    public BatchInfo getBatch() {
        return batch;
    }

    /** Server-assigned IRCv3 msgid, not the local storage row ID. */
    public String getIrcMessageId() {
        return ircMessageId;
    }

    /** IRCv3 +reply reference to the original message. */
    public String getReplyToIrcMessageId() {
        return replyToIrcMessageId;
    }

    public boolean isStatusMessage() {
        return statusMessage;
    }

    public static class Builder {

        protected MessageInfo messageInfo;

        public Builder() {
            messageInfo = new MessageInfo(null, new Date(), null, null);
        }

        public Builder(MessageSenderInfo info, String message, MessageType type) {
            messageInfo = new MessageInfo(info, new Date(), message, type);
        }

        public void setSender(MessageSenderInfo sender) {
            messageInfo.sender = sender;
        }

        public void setMessage(String message) {
            messageInfo.message = message;
        }

        public void setDate(Date date) {
            messageInfo.date = date;
        }

        public void setType(MessageType type) {
            messageInfo.type = type;
        }

        public void setBatch(BatchInfo batch) {
            messageInfo.batch = batch;
        }

        public void setIrcMessageId(String id) {
            messageInfo.ircMessageId = id == null || id.isEmpty() ? null : id;
        }

        public void setReplyToIrcMessageId(String id) {
            messageInfo.replyToIrcMessageId = id == null || id.isEmpty() ? null : id;
        }

        public void setStatusMessage(boolean statusMessage) {
            messageInfo.statusMessage = statusMessage;
        }

        public void setDelivery(DeliveryState state, String id, String error) {
            messageInfo.deliveryState = state;
            messageInfo.outgoingId = id;
            messageInfo.deliveryError = error;
        }

        public MessageInfo build() {
            MessageInfo ret = messageInfo;
            messageInfo = null;
            return ret;
        }

    }

}
