package io.mrarm.irc.chat;

import io.mrarm.chatlib.dto.MessageInfo;

/** Never turn a status-targeted message or a local event into a public reply. */
final class ReplyTarget {
    private ReplyTarget() { }
    static boolean isEligible(MessageInfo message) {
        return message != null && !message.isStatusMessage()
                && (message.getType() == MessageInfo.MessageType.NORMAL
                    || message.getType() == MessageInfo.MessageType.ME)
                && message.getIrcMessageId() != null && !message.getIrcMessageId().isEmpty()
                && message.getSender() != null && message.getSender().getNick() != null
                && !message.getSender().getNick().isEmpty()
                && message.getMessage() != null;
    }
}
