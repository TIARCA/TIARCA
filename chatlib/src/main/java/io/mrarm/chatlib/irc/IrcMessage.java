package io.mrarm.chatlib.irc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Parses a complete wire line without touching connection state. */
final class IrcMessage {
    final Map<String, String> tags = new HashMap<>();
    final List<String> params = new ArrayList<>();
    final MessagePrefix prefix;
    final String command;

    IrcMessage(String line) throws InvalidMessageException {
        int pos = 0;
        if (line.startsWith("@")) {
            int end = line.indexOf(' ');
            if (end <= 1) throw new InvalidMessageException();
            for (int start = 1; start < end;) {
                int next = line.indexOf(';', start);
                if (next < 0 || next > end) next = end;
                int eq = line.indexOf('=', start);
                if (eq < 0 || eq >= next) eq = next;
                if (eq == start) throw new InvalidMessageException();
                tags.put(line.substring(start, eq),
                        eq == next ? null : unescape(line.substring(eq + 1, next)));
                start = next + 1;
            }
            pos = skipSpaces(line, end);
        }
        if (pos < line.length() && line.charAt(pos) == ':') {
            int end = line.indexOf(' ', pos);
            if (end <= pos + 1) throw new InvalidMessageException();
            prefix = new MessagePrefix(line.substring(pos + 1, end));
            pos = skipSpaces(line, end);
        } else {
            prefix = null;
        }
        if (pos == line.length()) throw new InvalidMessageException();
        int end = line.indexOf(' ', pos);
        if (end < 0) end = line.length();
        command = line.substring(pos, end).toUpperCase(Locale.ROOT);
        if (command.isEmpty()) throw new InvalidMessageException();
        while ((pos = skipSpaces(line, end)) < line.length()) {
            if (line.charAt(pos) == ':') {
                params.add(line.substring(pos + 1));
                break;
            }
            end = line.indexOf(' ', pos);
            if (end < 0) end = line.length();
            params.add(line.substring(pos, end));
        }
    }

    private static int skipSpaces(String line, int pos) {
        while (pos < line.length() && line.charAt(pos) == ' ') pos++;
        return pos;
    }

    private static String unescape(String value) {
        if (value.indexOf('\\') < 0) return value;
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                if (++i == value.length()) break;
                c = value.charAt(i);
                switch (c) {
                    case ':': c = ';'; break;
                    case 's': c = ' '; break;
                    case 'r': c = '\r'; break;
                    case 'n': c = '\n'; break;
                }
            }
            out.append(c);
        }
        return out.toString();
    }
}
