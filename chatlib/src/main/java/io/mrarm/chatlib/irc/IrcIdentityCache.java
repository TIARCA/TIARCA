package io.mrarm.chatlib.irc;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Connection-local cache of server-observed IRC identities. Values may
 * be unavailable, and a cloaked host is not a user's real IP address.
 * No scripting permission is implied merely by caching data already received.
 */
public final class IrcIdentityCache {
    // Shared membership follows the actual joined channel rosters. Only
    // transient non-member lookups use a bounded cache.
    static final int MAX_RECENT = 4096;
    private static final long WHOX_WINDOW_MS = 20_000L;
    private static final String WHOX_TOKEN = "042";

    public static final class Identity {
        public final String ident;
        public final String host;
        public final String account;
        /** Realname observed in extended JOIN or a standard WHO/WHOIS reply. */
        public final String realname;
        /** True only after the server explicitly reported an account or logout. */
        public final boolean accountKnown;

        final Object privateSession;

        Identity(String ident, String host, String account, boolean accountKnown,
                 String realname, Object privateSession) {
            this.privateSession = privateSession;
            this.realname = realname;
            this.ident = ident;
            this.host = host;
            this.account = account;
            this.accountKnown = accountKnown;
        }
    }

    private final LinkedHashMap<String, Identity> recent =
            new LinkedHashMap<String, Identity>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Identity> eldest) {
                    return size() > MAX_RECENT;
                }
            };
    private static final java.util.concurrent.atomic.AtomicLong AUTHORIZATIONS=new java.util.concurrent.atomic.AtomicLong();
    private static final class Authorization {
        final long id=AUTHORIZATIONS.incrementAndGet();
    }
    public static long membershipId(Object token){
        return token instanceof Authorization?((Authorization)token).id:0;
    }
    private static final class SharedSession {
        String nick;
        int refs;
        Object authorization = new Authorization();
        Identity identity;
    }

    private final Map<String, SharedSession> shared = new HashMap<>();
    private final Map<String, Set<SharedSession>> channelMembers = new HashMap<>();
    private boolean membershipOverflow;
    private long whoxExpiresAt;

    private static String valid(String value, int max) {
        if (value == null || value.isEmpty() || value.length() > max ||
                value.indexOf('\0') >= 0 || value.indexOf('\r') >= 0 ||
                value.indexOf('\n') >= 0 || value.indexOf(' ') >= 0 ||
                value.indexOf(',') >= 0 || value.indexOf('\t') >= 0)
            return null;
        return value;
    }

    private static String key(String nick) {
        String good = valid(nick, 64);
        return good == null ? null : good.toLowerCase(Locale.ROOT);
    }

    private Identity find(String id) {
        SharedSession session = shared.get(id);
        return session != null ? session.identity : recent.get(id);
    }

    private void remember(String id, Identity identity) {
        SharedSession session = shared.get(id);
        if (session != null)
            session.identity = identity;
        else
            recent.put(id, identity);
    }

    public synchronized void note(String nick, String ident, String host, String account) {
        String id = key(nick);
        if (id == null) return;
        String user = valid(ident, 64);
        String hostname = valid(host, 192);
        String acct = valid(account, 64);
        boolean loggedOut = "0".equals(acct) || "*".equals(acct);
        if (loggedOut) acct = null;
        SharedSession sharedSession = shared.get(id);
        Identity old = find(id);
        // A reused nick or an unobserved mask change must not inherit an
        // account belonging to a different identity. Explicit CHGHOST is
        // handled separately and retains the verified account.
        if (old != null && ((user != null && old.ident != null && !user.equals(old.ident)) ||
                (hostname != null && old.host != null &&
                        !hostname.equalsIgnoreCase(old.host)))) {
            if (sharedSession != null) sharedSession.authorization = new Authorization();
            old = null;
        }
        boolean changedAccount = old != null && old.accountKnown && (loggedOut || acct != null)
                && !java.util.Objects.equals(old.account, acct);
        if (changedAccount && sharedSession != null)
            sharedSession.authorization = new Authorization();
        boolean accountKnown = loggedOut || acct != null ||
                (old != null && old.accountKnown);
        if (old != null) {
            if (user == null) user = old.ident;
            if (hostname == null) hostname = old.host;
            if (acct == null && !loggedOut) acct = old.account;
        }
        if (user != null || hostname != null || acct != null || accountKnown) {
            if (old != null && !changedAccount && accountKnown == old.accountKnown &&
                    java.util.Objects.equals(user, old.ident) &&
                    java.util.Objects.equals(hostname, old.host) &&
                    java.util.Objects.equals(acct, old.account)) return;
            Object session = old != null && !changedAccount ? old.privateSession :
                    sharedSession == null ? null : sharedSession.authorization;
            remember(id, new Identity(user, hostname, acct, accountKnown,
                    old == null ? null : old.realname, session == null ? new Object() : session));
        }
    }

    /** An explicit server CHGHOST identifies the same connected user. */
    public synchronized void changeHost(String nick, String ident, String host) {
        String id = key(nick);
        String user = valid(ident, 64), hostname = valid(host, 192);
        if (id == null || user == null || hostname == null) return;
        Identity old = find(id);
        remember(id, new Identity(user, hostname, old == null ? null : old.account,
                old != null && old.accountKnown, old == null ? null : old.realname,
                old == null ? new Object() : old.privateSession));
    }

    /** Store only a server-observed value attached to the current known mask. */
    public synchronized void noteRealname(String nick, String realname) {
        String id = key(nick);
        if (id == null || realname == null || realname.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256)
            return;
        for (int n = 0; n < realname.length(); n++) {
            char c=realname.charAt(n);
            if (Character.isISOControl(c)) return;
            if (Character.isHighSurrogate(c)) {
                if (n+1>=realname.length()||!Character.isLowSurrogate(realname.charAt(++n))) return;
            } else if (Character.isLowSurrogate(c)) return;
        }
        Identity old = find(id);
        if (old == null || old.ident == null || old.host == null || realname.equals(old.realname)) return;
        remember(id, new Identity(old.ident, old.host, old.account, old.accountKnown, realname,
                old.privateSession));
    }

    public synchronized Identity get(String nick) {
        String id = key(nick);
        return id == null ? null : find(id);
    }

    private static String channelKey(String channel) {
        String good = valid(channel, 192);
        return good == null ? null : good.toLowerCase(Locale.ROOT);
    }

    public synchronized void memberJoined(String channel, String nick) {
        String ch = channelKey(channel), id = key(nick);
        if (ch == null || id == null) return;
        Set<SharedSession> members = channelMembers.computeIfAbsent(ch, ignored -> new HashSet<>());
        SharedSession session = shared.get(id);
        if (session == null) {
            session = new SharedSession();
            session.identity = recent.remove(id);
            shared.put(id, session);
        }
        session.nick = nick;
        if (members.add(session)) session.refs++;
    }

    private void release(SharedSession session) {
        if (--session.refs == 0) {
            String id = key(session.nick);
            shared.remove(id);
            recent.remove(id);
        }
    }

    public synchronized void memberLeft(String channel, String nick) {
        String ch = channelKey(channel), id = key(nick);
        if (ch == null || id == null) return;
        Set<SharedSession> members = channelMembers.get(ch);
        SharedSession session = shared.get(id);
        if (members != null && members.remove(session)) {
            release(session);
            if (members.isEmpty()) channelMembers.remove(ch);
        } else if (!shared.containsKey(id)) {
            // A departure from an untracked roster must not leave stale data.
            recent.remove(id);
        }
    }

    /** Apply a completed NAMES roster, preserving identities still present. */
    public synchronized void replaceChannelMembers(String channel, Collection<String> nicks) {
        String ch = channelKey(channel);
        if (ch == null || nicks == null) return;
        Map<String, String> desired = new HashMap<>();
        for (String nick : nicks) {
            String id = key(nick);
            if (id != null) desired.put(id, nick);
        }
        Set<SharedSession> previous = channelMembers.get(ch);
        if (previous != null) {
            for (SharedSession session : new HashSet<>(previous))
                if (!desired.containsKey(key(session.nick))) memberLeft(ch, session.nick);
        }
        for (String nick : desired.values()) memberJoined(ch, nick);
    }

    public synchronized void channelLeft(String channel) {
        String ch = channelKey(channel);
        if (ch == null) return;
        Set<SharedSession> members = channelMembers.remove(ch);
        if (members != null)
            for (SharedSession session : members) release(session);
    }

    /** A fresh JOIN outside known shared channels cannot prove continuity of a nick. */
    public synchronized void prepareJoin(String nick) {
        String id = key(nick);
        if (id != null && !shared.containsKey(id))
            recent.remove(id);
    }

    /** Record incomplete membership evidence without losing known good identities. */
    public synchronized void markMembershipIncomplete() {
        membershipOverflow = true;
    }

    /** Number of locally observed shared channels for this nickname. */
    public synchronized int sharedChannelCount(String nick) {
        String id = key(nick);
        SharedSession session = shared.get(id);
        return session == null ? 0 : session.refs;
    }

    /** Does not alter LRU order while pruning transport-local recognition hints. */
    public synchronized boolean hasLiveObservation(String nick) {
        String id=key(nick);
        return id!=null&&(shared.containsKey(id)||recent.containsKey(id));
    }

    /** Local membership evidence only; a negative result can be incomplete. */
    public synchronized boolean hasSharedMember(String channel, String nick) {
        String ch = channelKey(channel), id = key(nick);
        Set<SharedSession> members = channelMembers.get(ch);
        return id != null && members != null && members.contains(shared.get(id));
    }

    /** Opaque lifetime token: changes when a nick leaves all shared channels,
     * is reused or changes nick. Null means continuity cannot be established. */
    public synchronized Object membershipToken(String channel, String nick) {
        return hasSharedMember(channel, nick) ? membershipToken(nick) : null;
    }

    /** Proof of uninterrupted shared membership, never inferred from nickname history. */
    public synchronized Object membershipToken(String nick) {
        SharedSession session = shared.get(key(nick));
        return session == null ? null : session.authorization;
    }

    /** PVT continuity survives an observed rename, unlike WHOIS authorization. */
    public synchronized Object privateSessionToken(String nick) {
        String id = key(nick);
        Identity identity = find(id);
        return identity == null ? membershipToken(nick) : identity.privateSession;
    }

    /** Exact server-observed spelling, so point lookup need not scan the roster. */
    public synchronized String sharedMemberNick(String channel, String nick) {
        return hasSharedMember(channel, nick) ? shared.get(key(nick)).nick : null;
    }

    /** Sticky for the connection; callers must not assume an exhaustive cache. */
    public synchronized boolean membershipTrackingComplete() {
        return !membershipOverflow;
    }

    public synchronized void rename(String oldNick, String newNick) {
        String previous = key(oldNick), next = key(newNick);
        if (previous == null || next == null) return;
        SharedSession session = shared.get(previous);
        if (previous.equals(next)) {
            if (session != null) session.nick = newNick;
            return;
        }
        // A nickname cannot have two live owners on the same IRC network.
        forget(newNick);
        recent.remove(next);
        if (session != null) {
            shared.remove(previous);
            session.authorization = new Authorization();
            session.nick = newNick;
            shared.put(next, session);
        } else {
            Identity identity = recent.remove(previous);
            if (identity != null) recent.put(next, identity);
        }
    }

    public synchronized void forget(String nick) {
        String id = key(nick);
        if (id == null) return;
        SharedSession session = shared.get(id);
        if (session != null) {
            java.util.Iterator<Set<SharedSession>> it = channelMembers.values().iterator();
            while (it.hasNext()) {
                Set<SharedSession> members = it.next();
                if (members.remove(session)) release(session);
                if (members.isEmpty()) it.remove();
            }
        }
        shared.remove(id);
        recent.remove(id);
    }

    public synchronized void clear() {
        shared.clear();
        recent.clear();
        channelMembers.clear();
        membershipOverflow = false;
        whoxExpiresAt = 0L;
    }

    /** Call only when the user approved an explicit WHOX request. */
    public synchronized void expectWhox() {
        whoxExpiresAt = System.currentTimeMillis() + WHOX_WINDOW_MS;
    }

    /**
     * Parses only the WHO/WHOIS fields with standardized positions; a WHOX
     * reply is accepted solely for our short-lived, explicit token.
     */
    public void noteNumeric(String command, List<String> params) {
        if (params == null) return;
        if ("352".equals(command) && params.size() >= 6) {
            note(params.get(5), params.get(2), params.get(3), null);
            if (params.size() >= 8) {
                String tail = params.get(7);
                int separator = tail.indexOf(' ');
                if (separator >= 0) noteRealname(params.get(5), tail.substring(separator + 1));
            }
        } else if ("311".equals(command) && params.size() >= 4) {
            note(params.get(1), params.get(2), params.get(3), null);
            if (params.size() >= 6) noteRealname(params.get(1), params.get(5));
        } else if ("330".equals(command) && params.size() >= 3) {
            note(params.get(1), null, null, params.get(2));
        } else if ("354".equals(command) && params.size() >= 7) {
            if (!acceptsWhox(params)) return;
            // WHOX replies follow the requested field order. The application
            // requests %tuhnfar: token, user, host, nick, flags, account, realname.
            // WHO #channel %tuhnfar,042 => 354 <me> 042 <user> <host>
            // <nick> <flags> <account>
            note(params.get(4), params.get(2), params.get(3), params.get(6));
            if (params.size() >= 8) noteRealname(params.get(4), params.get(7));
        }
    }

    public synchronized boolean acceptsWhox(List<String> params) {
        return params != null && params.size() >= 7 && System.currentTimeMillis() < whoxExpiresAt
                && WHOX_TOKEN.equals(params.get(1));
    }

    public static String whoxToken() {
        return WHOX_TOKEN;
    }
}
