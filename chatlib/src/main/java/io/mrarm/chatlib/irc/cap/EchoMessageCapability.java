package io.mrarm.chatlib.irc.cap;

import io.mrarm.chatlib.irc.MessagePrefix;
import io.mrarm.chatlib.irc.ServerConnectionData;
import java.util.List;
import java.util.Map;

/** IRCv3 server echo replaces synthetic local PRIVMSG/NOTICE echoes. */
public final class EchoMessageCapability extends Capability {
    @Override public String[] getNames() { return new String[]{"echo-message"}; }
    @Override public Object[] getHandledCommands() { return new Object[0]; }
    @Override public void handle(ServerConnectionData connection, MessagePrefix sender,
            String command, List<String> params, Map<String, String> tags) {
    }
}
