package io.mrarm.irc.lua;

import io.mrarm.chatlib.dto.StatusMessageInfo;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Formats actual AutoMod detection logs as bounded local-only server-tab notices. */
public final class LuaAutoModReport {
    private static final Pattern DETECTION = Pattern.compile(
            "^AutoMod(B|U|V4)? ([^\\s/]{1,12})/([^\\s]{1,64}) ([^\\s]{1,64}) " +
            "([0-9]{1,3}(?:\\.[0-9])?)% infrazione ([0-9]{1,6}) " +
            "\\((monitor|avviso|kick|ban|mute|tmute|tban|bankick|tbankick|escalation)\\)(?: motore (A|B1|B2|B|C))?" +
            "(?: rule ([A-Z0-9_]{1,24}) score (-?[0-9]{1,10}) threshold ([0-9]{1,3}) count ([0-9]{1,10}) refs ([a-f0-9:-]{1,64}(?:,[a-f0-9:-]{1,64})?))?" +
            "(?: aliases ([^\\s/:]{1,64}(?:/[^\\s/:]{1,64})*))?$");

    private static final int LOG_BYTES=512;
    private LuaAutoModReport() { }

    static boolean isNativeDetection(String event,String server,String channel,String nick,String line) {
        return line.startsWith("AutoModV4 ") && fromEventLog(event,server,channel,nick,line)!=null;
    }

    static int aliasBudget(String line) {
        return Math.max(0,LOG_BYTES-utf8Bytes(canonicalLine(line))-9);
    }

    private static int utf8Bytes(String line) {
        return line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    /** Existing log size is a presentation limit, never an identity limit. */
    static String withNativeAliases(String line,String nick,java.util.List<String> aliases) {
        String base=canonicalLine(line);
        StringBuilder out=new StringBuilder(base);
        int bytes=utf8Bytes(base);
        java.util.Set<String> seen=new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        seen.add(nick);
        boolean first=true;
        for (String alias:aliases) {
            if (alias==null || !alias.matches("[^\\s/:\\p{Cntrl}]{1,64}") || !seen.add(alias)) continue;
            String part=(first?" aliases ":"/")+alias;
            int size=utf8Bytes(part);
            if (bytes+size>LOG_BYTES) continue;
            out.append(part);bytes+=size;first=false;
        }
        return out.toString();
    }

    static String fromEventLog(String event, String server, String channel,
                               String nick, String line) {
        return fromEventLog(event, server, channel, nick, line, 0, null);
    }

    static String fromEventLog(String event, String server, String channel,
                               String nick, String line, long eventTimestamp,
                               String eventText) {
        if (!"message".equals(event) || server == null || channel == null ||
                nick == null || line == null) return null;
        Matcher match = DETECTION.matcher(line);
        if (!match.matches() || ((match.group(9) != null || match.group(14) != null)
                && !"V4".equals(match.group(1)))) return null;
        if (!match.group(2).equals(server.substring(0, Math.min(8, server.length()))) ||
                !match.group(3).equalsIgnoreCase(channel) ||
                !match.group(4).equalsIgnoreCase(nick)) return null;

        boolean behavioral = "C".equals(match.group(8));
        boolean slowAds = "B2".equals(match.group(8));
        boolean monitor = "monitor".equals(match.group(7));
        if ((behavioral || slowAds) && (!"V4".equals(match.group(1))
                || monitor != "0".equals(match.group(6)))) return null;

        String action = actionLabel(match.group(7));
        // This comes from the Lua decision. Authorization or the IRC server may
        // still reject the action; delivery is logged separately when attempted.
        boolean ad = "B".equals(match.group(1)) || "B".equals(match.group(8)) || "B1".equals(match.group(8));
        String explanation = ad
                ? ("V4".equals(match.group(1))
                    ? ": annunci riconosciuti, infrazione "
                    : ": annunci, concentrazione " + match.group(5) + "%, infrazione ")
                : ": ripetizione " + match.group(5) + "%, infrazione ";
        String aliases = match.group(14);
        String detection;
        if (slowAds || behavioral) {
            detection = slowAds ? ": annunci B2, concentrazione " + match.group(5) + "%"
                    : ": schema antispam C";
            if (!monitor) detection += ", infrazione " + match.group(6);
        } else {
            detection = explanation + match.group(6);
        }
        String result = match.group(3) + " - " + match.group(4) +
                (aliases == null ? "" : "/" + aliases) + detection + ", " + action;
        if ("V4".equals(match.group(1))) {
            if (eventTimestamp > 0 && eventTimestamp <= Long.MAX_VALUE / 1000L)
                result += " | " + new SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ROOT)
                        .format(new Date(eventTimestamp * 1000L));
            if (eventText != null) {
                // Keep the triggering text, not the Lua-normalized version. Bound
                // local presentation and prevent control characters from forging lines.
                String raw = eventText.replaceAll("[\\x00-\\x1F\\x7F]", " ");
                if (raw.length() > 1024) {
                    int end = Character.isHighSurrogate(raw.charAt(1023)) ? 1023 : 1024;
                    raw = raw.substring(0, end) + "…";
                }
                result += " | Messaggio: " + raw;
            }
        }
        return result;
    }

    private static String actionLabel(String code) {
        switch (code) {
            case "monitor": return "MONITORAGGIO";
            case "avviso": return "AVVISO";
            case "kick": return "KICK";
            case "ban": return "BAN";
            case "tban": return "BAN TEMPORANEO";
            case "bankick": return "KICK + BAN";
            case "tbankick": return "KICK + BAN TEMPORANEO";
            case "mute": return "MUTE";
            case "tmute": return "MUTE TEMPORANEO";
            default: return "ESCALATION";
        }
    }

    /** Local display metadata, created only after the existing event verification. */
    static Notice notice(String event, String server, String channel, String nick,
                         String line, long timestamp, String eventText) {
        String report = fromEventLog(event, server, channel, nick, line, timestamp, eventText);
        if (report == null) return null;
        Matcher m = DETECTION.matcher(line);
        if (!m.matches()) return null;
        String engine = m.group(8);
        if (engine == null) engine = "B".equals(m.group(1)) ? "B1" : "A";
        if ("B".equals(engine)) engine = "B1";
        String aliases = m.group(14);
        String explanation = "B2".equals(engine) ? "Concentrazione " + m.group(5) + "%" :
                "C".equals(engine) ? "Schema antispam" :
                "B1".equals(engine) ? ("V4".equals(m.group(1)) ? "Annunci riconosciuti" :
                        "Concentrazione " + m.group(5) + "%") :
                        "Ripetizione " + m.group(5) + "%";
        int rawAt = report.indexOf(" | Messaggio: ");
        String original = rawAt < 0 ? null : report.substring(rawAt + " | Messaggio: ".length());
        Date date = timestamp > 0 && timestamp <= Long.MAX_VALUE / 1000L ?
                new Date(timestamp * 1000L) : new Date();
        return new Notice(date, report, engine, channel, nick,
                aliases == null ? new String[0] : aliases.split("/"),
                m.group(7), Integer.parseInt(m.group(6)), explanation, original);
    }

    public static final class Notice extends StatusMessageInfo {
        public final String engine, channel, nick, explanation, original, action;
        public final String[] aliases;
        public final int level;
        private volatile String sent = "";
        private volatile String failure = "";
        private volatile String duration = "";

        private Notice(Date date, String report, String engine, String channel, String nick,
                       String[] aliases, String action, int level, String explanation, String original) {
            super(null, date, MessageType.NOTICE, report);
            this.engine = engine;
            this.channel = channel;
            this.nick = nick;
            this.aliases = aliases;
            this.action = action;
            this.level = level;
            this.explanation = explanation;
            this.original = original;
        }

        public boolean isMonitor() { return "monitor".equals(action); }
        public boolean isWarning() { return "avviso".equals(action); }
        boolean expectsDelivery() { return !isMonitor() && !isWarning() && !"escalation".equals(action); }

        public String actionText() {
            String actualDuration = duration;
            if (!actualDuration.isEmpty()) {
                if ("tmute".equals(action)) return "MUTE " + actualDuration;
                if ("tban".equals(action)) return "BAN " + actualDuration;
                if ("tbankick".equals(action)) return "KICK + BAN " + actualDuration;
            }
            return actionLabel(action);
        }

        public String sentText() { return sent; }
        public String failureText() { return failure; }

        synchronized boolean recordFailure(String targetChannel,String targetNick,String operation,String reason) {
            if(!channel.equals(targetChannel)||!nick.equals(targetNick)||isMonitor()||
                    "escalation".equals(action)||operation==null||operation.isEmpty()||
                    reason==null||reason.isEmpty())return false;
            String detail=operation+": "+reason;
            failure=failure.isEmpty()?detail:failure+" · "+detail;
            return true;
        }

        /** Correlate only commands belonging to the very same dispatch request. */
        synchronized boolean recordSent(String targetChannel, String targetNick,
                                        String command, String detail) {
            if (!channel.equals(targetChannel) || !nick.equals(targetNick)) return false;
            String expected = actionLabel(action);
            String commandUpper = command.toUpperCase(Locale.ROOT);
            boolean compound = "bankick".equals(action) || "tbankick".equals(action);
            if (isWarning() && ("AVVISO PVT".equals(commandUpper) || "NOTICE".equals(commandUpper))) {
                sent = commandUpper;
                return true;
            }
            if (!expectsDelivery() || !(expected.equals(commandUpper) ||
                    (compound && ("KICK".equals(commandUpper) ||
                            ("tbankick".equals(action) ? "BAN TEMPORANEO" : "BAN").equals(commandUpper)))))
                return false;
            String label = commandUpper;
            if (detail.startsWith("durata: ")) {
                String value = detail.substring("durata: ".length());
                if (value.matches("(?i)[1-9][0-9]?[hmd]")) {
                    duration = value.toUpperCase(Locale.ROOT);
                    label = commandUpper.replace(" TEMPORANEO", "") + " " + duration;
                }
            } else if (!detail.isEmpty()) {
                label += " (" + detail + ")";
            }
            sent = sent.isEmpty() ? label : sent + " · " + label;
            return true;
        }

        public boolean isClickableNick(String value) {
            return LuaModerationPolicy.validNick(value);
        }
    }

    /** Preserve the V4 wire format consumed by already installed Harvester scripts. */
    static String canonicalLine(String line) {
        int at = line.lastIndexOf(" aliases ");
        return at < 0 ? line : line.substring(0, at);
    }
}
