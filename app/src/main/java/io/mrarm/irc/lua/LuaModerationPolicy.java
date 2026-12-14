package io.mrarm.irc.lua;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import io.mrarm.irc.dialog.OperatorCommandComposer;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.dto.NickWithPrefix;

/**
 * Pure-Java validation: Lua only requests named operator actions, never raw
 * commands. The caller must additionally recheck live channel membership and
 * operator status, and enforce a per-script/server action rate limit.
 */
final class LuaModerationPolicy {
    static final String EJECT_HOST_DURATION = "6h";
    private LuaModerationPolicy() { }

    static boolean scoped(LuaScriptStore.Script script, String server, String sourceChannel,
                          String event, String targetChannel, boolean moderate) {
        if (script == null || !script.isEnabledOn(server) ||
                (moderate ? !script.allowModeration : !script.allowUserInfo) ||
                sourceChannel == null || sourceChannel.isEmpty() ||
                !sourceChannel.equals(targetChannel) ||
                !("command".equals(event) || (!moderate &&
                        "message".equals(event)) || (moderate &&
                        ("message".equals(event) || "join".equals(event) ||
                                "part".equals(event) || "quit".equals(event) ||
                                "nick".equals(event)))))
            return false;
        // Require one IRC channel; never a PVT, server tab or target list.
        return validAtom(targetChannel, 64, 96) &&
                "#&+!".indexOf(targetChannel.charAt(0)) >= 0;
    }

    static boolean validAtom(String atom, int maxChars, int maxBytes) {
        if (atom == null || atom.isEmpty() || atom.length() > maxChars ||
                atom.getBytes(StandardCharsets.UTF_8).length > maxBytes)
            return false;
        for (int i = 0; i < atom.length(); i++) {
            char c = atom.charAt(i);
            if (c <= 0x20 || c >= 0x7f || c == ':' || c == ',' ||
                    c == '*' || c == '?' || c == '!' || c == '@' ||
                    c == '#')
                if (!(i == 0 && (c == '#' || c == '!')))
                    return false;
        }
        return true;
    }

    static boolean validNick(String nick) {
        return validAtom(nick, 64, 96) &&
                "#&+!".indexOf(nick.charAt(0)) < 0;
    }

    static boolean validReason(String reason) {
        if (reason == null || reason.isEmpty() || reason.length() > 160 ||
                reason.getBytes(StandardCharsets.UTF_8).length > 220)
            return false;
        for (int i = 0; i < reason.length(); i++) {
            char c = reason.charAt(i);
            if (c == '\0' || c == '\r' || c == '\n' || c == '\001' || c == '\t')
                return false;
        }
        return true;
    }

    static boolean validBanHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 192 ||
                host.getBytes(StandardCharsets.UTF_8).length > 220)
            return false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c >= 0x7f || c == '*' || c == '?' ||
                    c == '@' || c == '!' || c == ',' || c == ':')
                return false;
        }
        return true;
    }

    static boolean isSelf(IRCCaseMapping mapping, String targetNick, String ownNick) {
        if (targetNick == null || ownNick == null) return false;
        return (mapping == null ? IRCCaseMapping.RFC1459 : mapping)
                .equals(targetNick, ownNick);
    }

    /** All live gates must still be satisfied at execution, not at callback time. */
    static boolean liveTargetAllowed(boolean connected, boolean operator,
                                     boolean targetPresent, boolean self,
                                     String nick) {
        return connected && operator && targetPresent && !self && validNick(nick);
    }

    /**
     * Automatic punitive actions must not target ops, halfops or voiced users.
     * A null prefix list represents an ordinary (unprefixed) IRC member;
     * only an unknown member must fail closed. MODE remains exempt to allow
     * existing Lua voice/devoice actions.
     */
    /**
     * Exception for an explicitly targeted, authenticated account on the same
     * incoming channel message. No privilege or self check is bypassed here:
     * the caller must still check operator status, live membership and self.
     * The host never trusts just the Lua-provided account claim.
     */
    static boolean blacklistOverrideAllowed(LuaScriptStore.Script script, String server,
                                            String event, String eventNick,
                                            String targetNick, String claimedAccount,
                                            String observedAccount, boolean accountKnown,
                                            IRCCaseMapping mapping) {
        return script != null && script.isEnabledOn(server) &&
                script.allowModeration && script.allowUserInfo &&
                "message".equals(event) &&
                validNick(eventNick) && validNick(targetNick) &&
                isSelf(mapping, targetNick, eventNick) &&
                accountKnown && (
                    ("*".equals(claimedAccount) && observedAccount == null) ||
                    (validAccount(claimedAccount) && validAccount(observedAccount) &&
                     claimedAccount.equalsIgnoreCase(observedAccount)));
    }

    private static boolean validAccount(String account) {
        if (account == null || account.isEmpty() || account.equals("*") ||
                account.equals("0") || account.length() > 64) return false;
        for (int i = 0; i < account.length(); i++) {
            char c = account.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                    (c >= '0' && c <= '9') || c == '_' || c == '.' ||
                    c == '-')) return false;
        }
        return true;
    }

    static boolean unprivilegedTarget(NickWithPrefix member) {
        return member != null && (member.getNickPrefixes() == null
                || member.getNickPrefixes().length() == 0);
    }

    /** V4 may moderate voice, but never halfops or higher. */
    static boolean v4VoiceTarget(LuaScriptStore.Script script, NickWithPrefix member) {
        return script != null && script.allowUserInfo && script.allowModeration &&
                v4Script(script) && targetHasVoice(member);
    }

    /** Only the actual live owner of the source nickname may receive an automatic
     * sanction or warning. The opaque token is transport-local and cannot be
     * reconstructed from an archived nickname, account or host. */
    static boolean sameObservedSender(Object capturedToken,Object currentToken,
                                      String[] captured,String ident,String host,
                                      String account,boolean accountKnown) {
        if(capturedToken==null||capturedToken!=currentToken||captured==null||
                captured.length!=LuaArchiveIdentity.CAPTURE_FIELDS||
                captured[0]==null||captured[0].isEmpty()||
                captured[1]==null||captured[1].isEmpty()||
                !captured[0].equals(ident)||!captured[1].equalsIgnoreCase(host))
            return false;
        String observed=captured[3];
        if(observed==null)return false;
        if(observed.isEmpty())return true; // Account was not known at ingress.
        if("*".equals(observed))return accountKnown&&account==null;
        return accountKnown&&account!=null&&observed.equalsIgnoreCase(account);
    }

    static boolean v4Script(LuaScriptStore.Script script) {
        return script != null && "automod_v4.lua".equals(script.name);
    }

    static boolean validObservedAccount(String account, boolean accountKnown) {
        return accountKnown && validAccount(account);
    }

    /** An explicitly typed /lua command may target a joined channel from
     * its own tab or the server tab, but never from another conversation. */
    static boolean scopedEject(LuaScriptStore.Script script, String server,
                               String sourceChannel, String event, String targetChannel) {
        return script != null && script.isEnabledOn(server) &&
                script.allowModeration && script.allowUserInfo &&
                "command".equals(event) && sourceChannel != null &&
                (sourceChannel.isEmpty() || sourceChannel.equals(targetChannel)) &&
                validAtom(targetChannel, 64, 96) &&
                "#&+!".indexOf(targetChannel.charAt(0)) >= 0;
    }

    /** The only prefixed member that can be expelled is a voice (+v).
     * Never allow an operator, halfop, owner or other privileged prefix. */
    static boolean ejectableTarget(NickWithPrefix member) {
        if (member == null) return false;
        String prefixes = member.getNickPrefixes() == null ? "" :
                member.getNickPrefixes().toString();
        return prefixes.isEmpty() || "+".equals(prefixes);
    }

    static boolean targetHasVoice(NickWithPrefix member) {
        return member != null && member.getNickPrefixes() != null &&
                "+".equals(member.getNickPrefixes().toString());
    }

    /** Preserve literal IRC hosts when a safe reduction cannot be inferred. */
    static boolean validEjectHost(String host) {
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

    static String revisedHost(String host) {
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

    /** A timed mute must use the server-advertised quiet extban; never a plain ban. */
    static String timedMuteCommand(OperatorCommandComposer.Dialect dialect,
                                   String channel, String duration, String host) {
        if(!validBanHost(host))return null;
        String[] args=restrictionArguments(dialect,channel,"*!*@"+host,true,true,duration);
        return args==null?null:String.join(" ",args);
    }

    /** Preflight the server's restriction syntax, before any compound kick. */
    static String[] restrictionArguments(OperatorCommandComposer.Dialect dialect,String channel,
                                         String mask,boolean mute,boolean timed,String duration) {
        if(dialect==null)return null;
        if(mute) {
            String acting=dialect.acting('m');
            if(acting==null)return null;
            mask=acting+mask;
        }
        if(!timed)return new String[]{"MODE",channel,"+b",mask};
        if(!duration.matches("(?i)[1-9][0-9]?[hmd]"))return null;
        String command=dialect.timedCommand(channel,duration,mask);
        if(command==null)return null;
        if(dialect.isInspStyle())return new String[]{"TBAN",channel,duration,mask};
        if(dialect.isUnrealStyle())return new String[]{"MODE",channel,"+b",
                command.substring(command.lastIndexOf(' ')+1)};
        return null;
    }

    /** Only this host suffix gets temporary no-nick and mute restrictions.
     * No channel-wide +N; permanent nickname/account bans remain separate. */
    static List<String> timedEjectHostMasks(OperatorCommandComposer.Dialect dialect,
                                            String hostSuffix) {
        if (dialect == null || hostSuffix == null ||
                !(hostSuffix.startsWith("*") ? hostSuffix.length() >= 4 &&
                        validBanHost(hostSuffix.substring(1).startsWith(".") ?
                                hostSuffix.substring(2) : hostSuffix.substring(1)) :
                        validEjectHost(hostSuffix)) ||
                !dialect.isInspStyle() || !dialect.supportsTimed() ||
                !"N:".equals(dialect.acting('N')) ||
                !"m:".equals(dialect.acting('m')) ||
                !"U:".equals(dialect.matching('U')))
            return null;
        String hostMask = "*!*@" + hostSuffix;
        return Arrays.asList("N:" + hostMask, "m:U:" + hostMask);
    }

    /** Compare every previously known mask component, even if the cache was incomplete. */
    static boolean whoisMatchesKnownMask(String expectedIdent, String expectedHost,
                                         String observedIdent, String observedHost) {
        return observedIdent != null && !observedIdent.isEmpty() && validEjectHost(observedHost) &&
                (expectedIdent == null || expectedIdent.equals(observedIdent)) &&
                (expectedHost == null || expectedHost.equalsIgnoreCase(observedHost));
    }

    /** A WHOIS must confirm the same observed user mask, not just the nickname. */
    static boolean sameWhoisMask(String expectedIdent, String expectedHost,
                                 String observedIdent, String observedHost) {
        return expectedIdent != null && !expectedIdent.isEmpty() &&
                expectedHost != null && !expectedHost.isEmpty() &&
                expectedIdent.equals(observedIdent) && expectedHost.equalsIgnoreCase(observedHost);
    }

    /** Separate opt-in RealMask variant. Never silently fall back to a host-only mask.
     * IRC globs cannot quote literal wildcard characters portably; use a single
     * character wildcard instead of an unbounded star, including for spaces.
     * Reject non-ASCII/control characters rather than guessing server matching semantics. */
    static List<String> timedEjectRealMasks(OperatorCommandComposer.Dialect dialect,
                                           String hostSuffix, String realname) {
        if (timedEjectHostMasks(dialect, hostSuffix) == null ||
                !"a:".equals(dialect.matching('a')) || realname == null ||
                realname.trim().isEmpty() || realname.length() > 256)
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
        String mask = "a:*!*@" + hostSuffix + "+" + pattern;
        return Arrays.asList("N:" + mask, "m:U:" + mask);
    }

    static boolean validRealMaskCommands(String channel, List<String> masks) {
        for (String mask : masks) {
            String command = "TBAN " + channel + " " + EJECT_HOST_DURATION + " " + mask;
            if (command.getBytes(StandardCharsets.UTF_8).length > 510) return false;
        }
        return true;
    }

    static boolean permittedMode(String mode) {
        return "+o".equals(mode) || "-o".equals(mode) ||
                "+v".equals(mode) || "-v".equals(mode);
    }
}
