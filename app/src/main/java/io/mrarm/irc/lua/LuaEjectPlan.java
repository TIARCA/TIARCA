package io.mrarm.irc.lua;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.mrarm.chatlib.irc.IrcIdentityCache;

/** Only explicitly confirmed, same-channel moderation commands may leave the editor. */
final class LuaEjectPlan {
    private LuaEjectPlan() {}

    static List<String> validate(List<String> selected, String channel, String nick) {
        if (selected == null || selected.isEmpty()) return null;
        List<String> checked = new ArrayList<>();
        for (String raw : selected) {
            if (raw == null) return null;
            for (int i=0;i<raw.length();i++)
                if (Character.isISOControl(raw.charAt(i))) return null;
            String line = raw.trim();
            if (line.startsWith("/")) line = line.substring(1);
            if (line.getBytes(StandardCharsets.UTF_8).length > 510) return null;
            String[] p = line.split(" +", 5);
            if (p.length < 3 || !channel.equals(p[1])) return null;
            switch (p[0].toUpperCase(java.util.Locale.ROOT)) {
                case "TBAN":
                    if (p.length != 4 || !p[2].matches("(?i)[1-9][0-9]*[smhdw]") ||
                            !mask(p[3])) return null;
                    break;
                case "MODE":
                    if (p.length != 4) return null;
                    if ("+b".equals(p[2]) || "-b".equals(p[2])) {
                        if (!mask(p[3])) return null;
                    } else if ("-v".equals(p[2]) || "+v".equals(p[2])) {
                        if (!nick.equals(p[3])) return null;
                    } else return null;
                    break;
                case "KICK":
                    String[] kick = line.split(" +", 4);
                    if (kick.length < 3 || !nick.equals(kick[2])) return null;
                    if (kick.length == 4 && (!kick[3].startsWith(":") ||
                            !LuaModerationPolicy.validReason(kick[3].substring(1)))) return null;
                    break;
                default: return null;
            }
            checked.add(line);
        }
        return checked;
    }

    private static boolean mask(String value) {
        if (value.isEmpty() || value.startsWith(":")) return false;
        for (int i=0;i<value.length();i++) {
            char c=value.charAt(i);
            if (c<=32 || c>=127) return false;
        }
        return true;
    }

    static boolean sameIdentity(IrcIdentityCache.Identity before, IrcIdentityCache.Identity after) {
        return before != null && after != null &&
                Objects.equals(before.ident, after.ident) &&
                before.host != null && after.host != null && before.host.equalsIgnoreCase(after.host) &&
                before.accountKnown == after.accountKnown &&
                Objects.equals(before.account, after.account) &&
                Objects.equals(before.realname, after.realname);
    }
}
