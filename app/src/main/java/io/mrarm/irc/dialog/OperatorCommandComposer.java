package io.mrarm.irc.dialog;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Builds operator commands without depending on Android UI state. */
public final class OperatorCommandComposer {
    private OperatorCommandComposer() { }

    /**
     * EXTBAN ISUPPORT describes syntax, not semantics. Only mappings explicitly known for
     * InspIRCd's letter syntax and UnrealIRCd 6's named syntax are generated automatically.
     */
    public static final class Dialect {
        private final String prefix;
        private final String advertised;
        private final boolean named;

        public Dialect(String extban, String accountExtban) {
            if (extban == null || !extban.contains(",")) {
                prefix = null;
                advertised = "";
                named = false;
            } else {
                int comma = extban.indexOf(',');
                prefix = extban.substring(0, comma);
                advertised = extban.substring(comma + 1);
                named = "~".equals(prefix);
            }
        }

        public boolean isInspStyle() { return prefix != null && prefix.isEmpty(); }
        public boolean isUnrealStyle() { return named; }
        public boolean hasExtbans() { return prefix != null; }

        private boolean hasLetter(char code) {
            return isInspStyle() && advertised.indexOf(code) >= 0;
        }

        private boolean hasName(String name) {
            if (!named || name == null) return false;
            for (String token : advertised.split(",")) {
                if (token.equalsIgnoreCase(name)) return true;
            }
            return false;
        }

        public String acting(char code) {
            if (hasLetter(code)) return code + ":";
            if (!named) return null;
            String name;
            switch (code) {
                case 'm': name = "quiet"; break;
                case 'N': name = "nickchange"; break;
                default: return null;
            }
            return hasName(name) ? "~" + name + ":" : null;
        }

        public String matching(char code) {
            if (hasLetter(code)) return code + ":";
            if (!named) return null;
            String name;
            switch (code) {
                case 'R': case 'U': name = "account"; break;
                case 'G': name = "country"; break;
                case 'r': name = "realname"; break;
                case 'j': name = "channel"; break;
                case 'z': name = "certfp"; break;
                default: return null;
            }
            return hasName(name) ? "~" + name + ":" : null;
        }

        public boolean supportsActing(char code) { return acting(code) != null; }
        public boolean supportsMatching(char code) { return matching(code) != null; }

        public boolean supportsTimed() {
            return isInspStyle() || hasName("time");
        }

        public String matchingMask(char code, String hostMask, String account,
                                   Map<Character, String> values) {
            String token = matching(code);
            if (token == null) return null;
            if (code == 'U') {
                // UnrealIRCd uses ~account:0 for every unauthenticated user.
                // It cannot preserve a host mask, so never silently broaden a host-specific ban.
                if (named) return "*!*@*".equals(hostMask) ? "~account:0" : null;
                return token + hostMask;
            }
            String value = code == 'R' ? account : values.get(code);
            if (!validParameter(value)) return null;
            return token + value;
        }

        public String timedCommand(String channel, String duration, String mask) {
            if (duration == null || !duration.matches("(?i)[1-9][0-9]{0,8}[smhdw]")) return null;
            if (isInspStyle()) return "TBAN " + channel + " " + duration + " " + mask;
            if (!hasName("time")) return null;
            long count = Long.parseLong(duration.substring(0, duration.length() - 1));
            char unit = Character.toLowerCase(duration.charAt(duration.length() - 1));
            long multiplier = unit == 's' ? 0 : unit == 'm' ? 1 :
                    unit == 'h' ? 60 : unit == 'd' ? 1440 : 10080;
            // UnrealIRCd's ~time accepts minutes; do not silently round sub-minute durations.
            if (multiplier == 0 || count > Integer.MAX_VALUE / multiplier) return null;
            return "MODE " + channel + " +b ~time:" + (count * multiplier) + ":" + mask;
        }
    }

    public static final class State {
        public String channel, nick, ident, host, account, realname;
        public final Map<Character, Boolean> currentModes = new LinkedHashMap<>();
        public final Map<Character, String> matchingValues = new LinkedHashMap<>();
    }

    public static final class Result {
        public final List<String> commands;
        public final String error;
        private Result(List<String> commands, String error) {
            this.commands = Collections.unmodifiableList(commands);
            this.error = error;
        }
        public String preview() {
            return commands.isEmpty()?"":"/"+String.join("\n/",commands);
        }
    }

    private static Result invalid(String reason) {
        return new Result(Collections.emptyList(),reason);
    }

    public static boolean validBanHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 192)
            return false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c >= 0x7f || "*?@!,:".indexOf(c) >= 0)
                return false;
        }
        return true;
    }

    public static boolean validEjectHost(String host) {
        if (host == null || host.isEmpty() || host.indexOf('+') >= 0) return false;
        if (host.indexOf(':') >= 0) {
            // Numeric IPv6 only: no DNS lookups, scopes, or extban syntax.
            if (host.length() > 45 || !host.matches("[0-9A-Fa-f:.]+")) return false;
            try {
                java.net.InetAddress.getByName(host);
                return true;
            } catch (java.net.UnknownHostException ex) {
                return false;
            }
        }
        if (!validBanHost(host) || host.startsWith(".") || host.endsWith(".") ||
                host.contains("..")) return false;
        if (host.matches("[0-9.]+") && host.indexOf('.') >= 0) {
            String[] parts = host.split("\\.", -1);
            if (parts.length != 4) return false;
            for (String part : parts) {
                if (part.length() > 3 || Integer.parseInt(part) > 255) return false;
            }
        }
        return true;
    }

    public static String revisedHost(String host) {
        if (!validEjectHost(host)) return null;
        // Recognize the observed SimosNap cloak layouts. Manual Kill/Espelli
        // deliberately target the retained provider or IP-cloak suffix.
        // Unknown layouts keep the complete host instead of guessing.
        if (host.regionMatches(true, 0, "SimosNap-", 0, 9)) {
            String lower = host.toLowerCase(Locale.ROOT);
            if (lower.matches("simosnap-[a-z0-9]{6}(?:net|subs)(?:\\.[a-z0-9-]+){2,}"))
                return "*" + host.substring("SimosNap-".length() + 6);
            // Short cloaks ending in e.g. 37.IP are valid too. Keep every
            // suffix label after the opaque first component; never reduce to *.IP.
            if (lower.matches("simosnap-[a-z0-9]+(?:\\.[a-z0-9]{1,8}){1,4}\\.ip"))
                return "*" + host.substring(host.indexOf('.'));
            return host;
        }
        if (host.indexOf(':') >= 0) return host;
        if (host.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+"))
            return "*" + host.substring(host.indexOf('.') + 1);
        int firstDot = host.indexOf('.');
        if (firstDot < 1 || firstDot == host.lastIndexOf('.')) return host;
        return "*." + host.substring(firstDot + 1);
    }

    /** Encode an observed realname without silently broadening wildcards. */
    public static String realnamePattern(String realname) {
        if (realname == null || realname.trim().isEmpty() || realname.length() > 256)
            return null;
        StringBuilder pattern = new StringBuilder(realname.length());
        boolean literal = false;
        for (int i = 0; i < realname.length(); i++) {
            char ch = realname.charAt(i);
            if (ch < 32 || ch >= 127) return null;
            if (ch == ' ' || ch == '*' || ch == '?' || ch == '+') {
                pattern.append('?');
            } else {
                pattern.append(ch);
                literal = true;
            }
        }
        if (!literal) return null;
        return pattern.toString();
    }

    /** Exact archived atoms only: never turn an observed wildcard into a broad mask. */
    public static String archiveMask(int field,String value) {
        if(value==null||value.isEmpty()||value.matches(".*[\\s\\p{Cntrl}*?,].*"))return null;
        switch(field) {
            case 0: return nicknameAtom(value)?value+"!*@*":null;
            case 1: return literalAtom(value)?"*!"+value+"@*":null;
            case 2: return validEjectHost(value)?"*!*@"+value:null;
            case 4:
                int bang=value.indexOf('!'),at=value.indexOf('@');
                if(bang<1||at<=bang+1||at==value.length()-1||value.indexOf('!',bang+1)>=0||value.indexOf('@',at+1)>=0)return null;
                return nicknameAtom(value.substring(0,bang))&&literalAtom(value.substring(bang+1,at))
                        &&validEjectHost(value.substring(at+1))?value:null;
            default: return null;
        }
    }

    public static final int MAX_ACTIONS = 20;
    public enum Kind { BAN, UNBAN, KICK, MODE }
    public enum Target { HOST, REDUCED_HOST, NICK, IDENT, IDENT_HOST, NICK_HOST, FULL_MASK, ACCOUNT_NICK, CUSTOM }

    /** A reusable rule, not a command containing the previous user's identity. */
    public static final class Action {
        public final Kind kind;
        public final Target target;
        public final char acting, matching;
        public final boolean unauthenticated;
        public final String duration, value, reason, mode, customMask;

        public Action(Kind kind, Target target, char acting, char matching, boolean unauthenticated,
                      String duration, String value, String reason, String mode, String customMask) {
            this.kind = kind;
            this.target = target;
            this.acting = acting;
            this.matching = matching;
            this.unauthenticated = unauthenticated;
            this.duration = duration;
            this.value = value;
            this.reason = reason;
            this.mode = mode;
            this.customMask = customMask;
        }

        public static Action ban(Target target, char acting, char matching, boolean unauth, String duration) {
            return new Action(Kind.BAN, target, acting, matching, unauth, duration, "", "", "", "");
        }
        public static Action kick(String reason) {
            return new Action(Kind.KICK, Target.NICK, '\0', '\0', false, "", "", reason, "", "");
        }
        public static Action mode(String mode) {
            return new Action(Kind.MODE, Target.NICK, '\0', '\0', false, "", "", "", mode, "");
        }
        public boolean portable() {
            return kind != null && target != null && (kind == Kind.KICK || kind == Kind.MODE ||
                    (target != Target.CUSTOM && (value == null || value.isEmpty())));
        }
    }

    static String nextMode(State s, List<Action> actions, char mode) {
        if(!s.currentModes.containsKey(mode)) return null;
        boolean enabled=Boolean.TRUE.equals(s.currentModes.get(mode));
        for(Action a:actions) {
            if(a.kind==Kind.KICK) return null;
            if(a.kind==Kind.MODE&&a.mode.length()==2&&a.mode.charAt(1)==mode)
                enabled=a.mode.charAt(0)=='+';
        }
        return (enabled?"-":"+")+mode;
    }

    static List<Action> quickActions(boolean kick,boolean ban,String reason,Action draft){
        List<Action> plan=new ArrayList<>(2);
        if(kick)plan.add(Action.kick(reason));
        if(ban)plan.add(draft);
        return plan;
    }

    /** The Kill preset is built from the same rules in Lua and the operator panel. */
    public static List<Action> killActions(String nick, String account, boolean voice, String reason) {
        List<Action> actions = new ArrayList<>();
        actions.add(Action.ban(Target.REDUCED_HOST, 'N', 'a', false, "6h"));
        actions.add(Action.ban(Target.REDUCED_HOST, 'm', 'a', true, "6h"));
        if (voice) actions.add(Action.mode("-v"));
        actions.add(Action.kick(reason));
        if (observedAccount(account)) actions.add(Action.ban(Target.HOST, '\0', 'R', false, ""));
        actions.add(Action.ban(Target.NICK, '\0', '\0', false, ""));
        if (observedAccount(account) && !account.equalsIgnoreCase(nick))
            actions.add(Action.ban(Target.ACCOUNT_NICK, '\0', '\0', false, ""));
        return actions;
    }

    public static boolean observedAccount(String account) {
        return account != null && account.matches("[A-Za-z0-9_.-]{1,64}") && !"0".equals(account);
    }

    private static boolean literalAtom(String value) {
        return validParameter(value) && !value.matches(".*[!@*,?+].*") && !value.startsWith(":");
    }

    private static boolean nicknameAtom(String value) {
        return literalAtom(value) && value.indexOf(':') < 0 && value.indexOf('#') < 0 &&
                value.indexOf('&') < 0;
    }

    private static String targetMask(Action a, State s) {
        boolean host = validEjectHost(s.host);
        boolean nick = nicknameAtom(s.nick);
        boolean ident = literalAtom(s.ident);
        switch (a.target) {
            case HOST: return host ? "*!*@" + s.host : null;
            case REDUCED_HOST:
                String reduced = revisedHost(s.host);
                return reduced == null ? null : "*!*@" + reduced;
            case NICK: return nick ? s.nick + "!*@*" : null;
            case IDENT: return ident ? "*!" + s.ident + "@*" : null;
            case IDENT_HOST: return host && ident ? "*!" + s.ident + "@" + s.host : null;
            case NICK_HOST: return host && nick ? s.nick + "!*@" + s.host : null;
            case FULL_MASK: return host && nick && ident ? s.nick + "!" + s.ident + "@" + s.host : null;
            case ACCOUNT_NICK: return observedAccount(s.account) ? s.account + "!*@*" : null;
            case CUSTOM: return validParameter(a.customMask) && !a.customMask.startsWith(":") ? a.customMask : null;
            default: return null;
        }
    }

    /** Compose one restriction, including explicitly supported nested matching.
     * Multiple matching targets never produce an implicit Cartesian product. */
    public static String actionMask(Action a, State s, Dialect dialect) {
        if (a == null || a.target == null || dialect == null) return null;
        String base = targetMask(a, s);
        String target;
        if (a.matching == '\0') {
            target = base;
        } else if (a.matching == 'a') {
            String pattern = realnamePattern(s.realname);
            if (!"a:".equals(dialect.matching('a')) || base == null ||
                    base.indexOf('+') >= 0 || pattern == null) return null;
            target = "a:" + base + "+" + pattern;
        } else if (a.matching == 'R') {
            if (!observedAccount(s.account)) return null;
            target = dialect.matchingMask('R', "", s.account, Collections.emptyMap());
        } else {
            Map<Character,String> values = new LinkedHashMap<>();
            String value = a.value;
            if ((value == null || value.isEmpty()) && a.matching == 'r')
                value = realnamePattern(s.realname);
            if ((value == null || value.isEmpty()) && a.matching == 'G')
                value = s.matchingValues.get('G');
            if (a.matching == 'G' && (value == null || !value.matches("(?i)[A-Z]{2}"))) return null;
            if (a.matching == 'U' && base == null) return null;
            values.put(a.matching, value);
            target = dialect.matchingMask(a.matching, base, s.account, values);
        }
        if (!validParameter(target)) return null;
        if (a.unauthenticated) {
            // The one nested matching form established by Kill. Do not guess on other dialects.
            if (a.matching != 'a' || !"U:".equals(dialect.matching('U'))) return null;
            target = "U:" + target;
        }
        if (a.acting != '\0') {
            String actingToken = dialect.acting(a.acting);
            if (actingToken == null) return null;
            target = actingToken + target;
        }
        return target;
    }

    /** All-or-nothing local preflight. IRC itself cannot guarantee transactional execution. */
    public static Result buildSequence(State s, Dialect dialect, List<Action> actions) {
        List<String> commands = new ArrayList<>();
        if (!validParameter(s.channel) || !nicknameAtom(s.nick) || actions == null ||
                actions.size() > MAX_ACTIONS)
            return invalid("Invalid target or too many actions");
        boolean kicked = false;
        for (Action a : actions) {
            if (a == null || a.kind == null || a.target == null)
                return invalid("Invalid action");
            String command;
            switch (a.kind) {
                case KICK:
                    if (kicked) return invalid("Multiple kicks");
                    String reason = a.reason == null ? "" : a.reason.trim();
                    if (reason.matches(".*[\\p{Cntrl}].*") || reason.indexOf('\n') >= 0 ||
                            reason.indexOf('\r') >= 0)
                        return invalid("Invalid kick reason");
                    command = "KICK " + s.channel + " " + s.nick +
                            (reason.isEmpty() ? "" : " :" + reason);
                    kicked = true;
                    break;
                case MODE:
                    if (kicked || a.mode == null || !a.mode.matches("[+-][A-Za-z]") ||
                            !s.currentModes.containsKey(a.mode.charAt(1)))
                        return invalid("Invalid member mode or order");
                    command = "MODE " + s.channel + " " + a.mode + " " + s.nick;
                    break;
                case BAN:
                case UNBAN:
                    String mask = actionMask(a, s, dialect);
                    if (mask == null) return invalid("Unsupported or incomplete mask");
                    if (a.kind == Kind.UNBAN) {
                        if (a.duration != null && !a.duration.isEmpty())
                            return invalid("Unban cannot have a duration");
                        command = "MODE " + s.channel + " -b " + mask;
                    } else if (a.duration == null || a.duration.isEmpty()) {
                        command = "MODE " + s.channel + " +b " + mask;
                    } else {
                        command = dialect.timedCommand(s.channel, a.duration, mask);
                        if (command == null)
                            return invalid("Unsupported or invalid duration");
                    }
                    break;
                default: return invalid("Invalid action");
            }
            commands.add(command);
        }
        Result result=new Result(commands,null);
        if(commands.isEmpty())return result;
        Result parsed=parsePreview(result.preview(),s.channel);
        return parsed.error==null?parsed:invalid(parsed.error);
    }

    public static Result buildKill(State s, Dialect dialect, boolean voice, String reason) {
        if (s.account != null && !s.account.isEmpty() && !"*".equals(s.account) &&
                !"0".equals(s.account) && !observedAccount(s.account))
            return invalid("Invalid observed account");
        return buildSequence(s, dialect, killActions(s.nick, s.account, voice, reason));
    }

    private static boolean validParameter(String v) {
        return v != null && !v.isEmpty() && !v.matches(".*[\\s\\p{Cntrl}].*");
    }

    /**
     * Preview is executable: each line is a separate command. Restrict it to moderation
     * commands targeting the opened channel; no arbitrary commands or embedded CR/LF.
     * Return raw protocol commands (without the client-side leading slash).
     */
    public static Result parsePreview(String text, String channel) {
        List<String> commands = new ArrayList<>();
        if (text == null || !validParameter(channel))
            return new Result(commands, "Invalid preview/channel");
        for (String raw : text.split("\n", -1)) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("/")) line = line.substring(1);
            if (line.indexOf('\r') >= 0 || line.indexOf('\0') >= 0 ||
                    line.getBytes(StandardCharsets.UTF_8).length > 510)
                return new Result(commands, "Invalid or oversized IRC command");
            String[] parts = line.split("\\s+", 3);
            if (parts.length < 3 || !parts[1].equalsIgnoreCase(channel) ||
                    !(parts[0].equalsIgnoreCase("MODE") ||
                      parts[0].equalsIgnoreCase("KICK") ||
                      parts[0].equalsIgnoreCase("TBAN")))
                return new Result(commands, "Only channel MODE, KICK or TBAN commands are allowed");
            commands.add(line);
            if (commands.size() > MAX_ACTIONS)
                return new Result(commands, "Too many commands");
        }
        if (commands.isEmpty()) return new Result(commands, "No commands selected");
        return new Result(commands, null);
    }
}
