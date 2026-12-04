package io.mrarm.chatlib.irc;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/** Builds a single IRC reply without allowing metadata or text to inject IRC commands. */
final class ReplyWire {
    final byte[] bytes;
    final String text;
    final Map<String, String> tags;

    private ReplyWire(byte[] bytes, String text, Map<String, String> tags) {
        this.bytes = bytes;
        this.text = text;
        this.tags = tags;
    }

    static ReplyWire create(String target, String nick, String originalId, String body,
                            boolean tagged, Charset charset) throws IOException {
        if (!validToken(target) || !validToken(nick) || body == null || body.trim().isEmpty()
                || body.indexOf('\r') >= 0 || body.indexOf('\n') >= 0
                || body.indexOf('\0') >= 0 || body.indexOf('\1') >= 0)
            throw new IOException("Invalid IRC reply");
        if (originalId == null || originalId.isEmpty() || originalId.charAt(0) == ':'
                || originalId.indexOf(' ') >= 0 || originalId.indexOf('\r') >= 0
                || originalId.indexOf('\n') >= 0 || originalId.indexOf('\0') >= 0)
            throw new IOException("Invalid IRC reply reference");

        String text = nick + ": " + body;
        byte[] command = (IRCConnection.formatCommand("PRIVMSG", true, target, text) + "\r\n")
                .getBytes(charset);
        if (command.length > 512)
            throw new IOException("IRC reply is too long");
        if (!tagged)
            return new ReplyWire(command, text, Collections.emptyMap());

        String escaped = originalId.replace("\\", "\\\\").replace(";", "\\:");
        byte[] prefix = ("@+reply=" + escaped + " ").getBytes(StandardCharsets.UTF_8);
        if (prefix.length > 4096)
            throw new IOException("IRC reply reference is too long");
        byte[] bytes = new byte[prefix.length + command.length];
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        System.arraycopy(command, 0, bytes, prefix.length, command.length);
        return new ReplyWire(bytes, text, Collections.singletonMap("+reply", originalId));
    }

    private static boolean validToken(String value) {
        if (value == null || value.isEmpty() || value.charAt(0) == ':')
            return false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= ' ' || ch == ',' || ch == '\u007f')
                return false;
        }
        return true;
    }
}
