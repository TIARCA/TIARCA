package io.mrarm.chatlib.irc.cap;

import io.mrarm.chatlib.irc.MessagePrefix;
import io.mrarm.chatlib.irc.ServerConnectionData;
import java.util.List;
import java.util.Map;

/** IRCv3 message-tags. Unsupported tag-only events must not appear in chat history. */
public final class MessageTagsCapability extends Capability {
    @Override public String[] getNames() { return new String[]{"message-tags"}; }
    @Override public Object[] getHandledCommands() { return new Object[]{"TAGMSG"}; }
    @Override public void handle(ServerConnectionData connection, MessagePrefix sender,
            String command, List<String> params, Map<String, String> tags) {
        // No tag-only features are rendered yet.
    }
}
