package io.mrarm.irc.dialog;

import java.util.Arrays;
import java.util.List;

import io.mrarm.chatlib.dto.ChannelModeMessageInfo;
import io.mrarm.chatlib.dto.KickMessageInfo;
import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.dto.NickChangeMessageInfo;
import io.mrarm.chatlib.dto.TopicWhoTimeMessageInfo;

import static io.mrarm.chatlib.dto.MessageInfo.MessageType.*;

/** Searchable fields from stored IRC messages, independent of chat display formatting. */
final class ChatMessageSearchContent {
    private ChatMessageSearchContent() { }

    static List<MessageInfo.MessageType> types(boolean includeEvents) {
        return includeEvents
                ? Arrays.asList(NORMAL, NOTICE, ME, JOIN, PART, QUIT, NICK_CHANGE,
                        MODE, TOPIC, TOPIC_WHOTIME, KICK, PRIVATE_PRESENCE_OFFLINE)
                : Arrays.asList(NORMAL, NOTICE, ME);
    }

    static boolean isPresence(MessageInfo.MessageType type) {
        return type == JOIN || type == PART || type == QUIT || type == PRIVATE_PRESENCE_OFFLINE;
    }

    static boolean isSearchable(MessageInfo message) {
        return types(true).contains(message.getType()) &&
                (!types(false).contains(message.getType()) || message.getMessage() != null);
    }

    private static String nick(MessageSenderInfo sender) {
        return sender == null || sender.getNick() == null ? "" : sender.getNick();
    }

    static String nick(MessageInfo message) {
        return nick(message.getSender());
    }

    static String body(MessageInfo message) {
        String text = message.getMessage() == null ? "" : message.getMessage();
        switch (message.getType()) {
            case NORMAL:
            case NOTICE:
            case ME:
                return text;
            case MODE:
                StringBuilder modes = new StringBuilder("MODE");
                if (message instanceof ChannelModeMessageInfo) {
                    for (ChannelModeMessageInfo.Entry entry : ((ChannelModeMessageInfo) message).getEntries()) {
                        modes.append(' ').append(entry.isRemoved() ? '-' : '+').append(entry.getMode());
                        if (entry.getParam() != null)
                            modes.append(' ').append(entry.getParam());
                    }
                }
                return modes.toString();
            case KICK:
                return "KICK " + (message instanceof KickMessageInfo
                        ? ((KickMessageInfo) message).getKickedNick() : "") + suffix(text);
            case NICK_CHANGE:
                return "NICK " + (message instanceof NickChangeMessageInfo
                        ? ((NickChangeMessageInfo) message).getNewNick() : "");
            case TOPIC_WHOTIME:
                return "TOPIC " + (message instanceof TopicWhoTimeMessageInfo
                        ? nick(((TopicWhoTimeMessageInfo) message).getSetBy()) : "");
            case PRIVATE_PRESENCE_OFFLINE:
                return "OFFLINE";
            default:
                return message.getType().name() + suffix(text);
        }
    }

    private static String suffix(String text) {
        return text.isEmpty() ? "" : " " + text;
    }

    static int indexOfIgnoreCase(String text, String value, int from) {
        return indexOfIgnoreCase(text, value, from, false);
    }

    /** Literal matching, preserving UTF-16 offsets for Android highlighting. */
    static int indexOfIgnoreCase(String text, String value, int from, boolean wholeWords) {
        if (value.isEmpty()) return -1;
        for (int i = Math.max(0, from); i <= text.length() - value.length(); i++) {
            int end = i + value.length();
            if (text.regionMatches(true, i, value, 0, value.length()) &&
                    (!wholeWords || ((i == 0 || !isWordCharacter(text.codePointBefore(i))) &&
                            (end == text.length() || !isWordCharacter(text.codePointAt(end))))))
                return i;
        }
        return -1;
    }

    private static boolean isWordCharacter(int codePoint) {
        int type = Character.getType(codePoint);
        return Character.isLetterOrDigit(codePoint) || codePoint == '_' ||
                type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK ||
                type == Character.ENCLOSING_MARK;
    }

    static boolean matches(String nick, String body, String value) {
        return matches(nick, body, value, false);
    }

    static boolean matches(String nick, String body, String value, boolean wholeWords) {
        return indexOfIgnoreCase(nick, value, 0, wholeWords) >= 0 ||
                indexOfIgnoreCase(body, value, 0, wholeWords) >= 0;
    }
}
