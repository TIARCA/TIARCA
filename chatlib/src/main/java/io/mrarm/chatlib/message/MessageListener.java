package io.mrarm.chatlib.message;

import io.mrarm.chatlib.dto.MessageId;
import io.mrarm.chatlib.dto.MessageInfo;

public interface MessageListener {

    void onMessage(String channel, MessageInfo message, MessageId messageId);

    /** Replacement of an existing row; not a new message or notification. */
    default void onMessageUpdated(String channel, MessageInfo message, MessageId messageId) {}

    /** Local history changed; not a new IRC message. */
    default void onPrivateHistoriesDeleted() {}

}
