package io.mrarm.irc.lua;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import io.mrarm.chatlib.dto.MessageSenderInfo;
import io.mrarm.chatlib.irc.ChannelData;
import io.mrarm.chatlib.irc.IrcIdentityCache;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.irc.ServerConnectionData;

/** Queries local observations only: no network WHO, no private tabs, no Lua access to the host. */
final class LuaIdentityQuery {
    static final int MAX_SCAN = 65536;
    private static final int BATCH = 256;
    final String kind, token, channel;
    final int offset, limit;
    final String nick, ident, host, account, prefix, auth;
    private boolean includeState;
    // A continuation owns a single frozen, filtered roster. No global cache,
    // no second scan and no reference to a previous connection after completion.
    private RosterSnapshot snapshot;
    private ChannelListSnapshot channelList;
    private int expectedNext=-1;
    private static final long IDLE_NANOS=180_000_000_000L;
    private static final class RosterSnapshot {
        final ServerConnectionData connection;
        final ChannelData channel;
        final ArrayList<String[]> rows;
        final boolean complete;
        long lastProgress;
        RosterSnapshot(ServerConnectionData connection,ChannelData channel,
                       ArrayList<String[]> rows,boolean complete) {
            this.connection=connection;this.channel=channel;this.rows=rows;
            this.complete=complete;lastProgress=System.nanoTime();
        }
    }

    private static final class ChannelListSnapshot {
        final ServerConnectionData connection;
        final List<LuaChannelSnapshot.ChannelEntry> rows;
        final boolean complete;
        long lastProgress;
        ChannelListSnapshot(ServerConnectionData data) {
            connection=data;
            rows=LuaChannelSnapshot.collect(data);
            complete=rows.size()==data.getJoinedChannelList().size();
            lastProgress=System.nanoTime();
        }
    }

    private LuaIdentityQuery(String kind, String token, String channel, int offset, int limit,
                             String nick, String ident, String host, String account,
                             String prefix, String auth) {
        this.kind = kind; this.token = token; this.channel = channel;
        this.offset = offset; this.limit = limit;
        this.nick = nick; this.ident = ident; this.host = host; this.account = account;
        this.prefix = prefix; this.auth = auth;
    }

    static LuaIdentityQuery parse(String channel, String wire) {
        if (channel == null || wire == null || wire.getBytes(StandardCharsets.UTF_8).length > 512)
            return null;
        String[] f = wire.split("\\t", -1);
        if (f.length < 2 || !valid(f[1], 64) || f[1].isEmpty()) return null;
        if ("c".equals(f[0]) && (f.length==2||f.length==3) && channel.isEmpty()) {
            try {
                int offset=f.length==2?0:Integer.parseInt(f[2]);
                if(offset<0)return null;
                return new LuaIdentityQuery("c",f[1],"",offset,LuaChannelSnapshot.MAX_CHANNELS,"","","","","","");
            } catch(NumberFormatException invalid){return null;}
        }
        if (!valid(channel, 96) || channel.isEmpty() || channel.length() > 64) return null;
        if ("u".equals(f[0]) && f.length == 3 && valid(f[2], 95) &&
                !f[2].isEmpty() && f[2].length() <= 64)
            return new LuaIdentityQuery("u", f[1], channel, 0, 1, f[2], "", "", "", "", "");
        if (!"r".equals(f[0]) || (f.length != 10 && f.length != 11) ||
                (f.length == 11 && !"state".equals(f[10]))) return null;
        try {
            int offset = Integer.parseInt(f[2]), limit = Integer.parseInt(f[3]);
            int[] caps = {95, 95, 255, 95, 31, 16};
            for (int i = 0; i < caps.length; i++)
                if (!valid(f[i + 4], caps[i])) return null;
            if (offset < 0 || offset > MAX_SCAN || limit < 1 ||
                    limit > LuaUserSnapshot.MAX_USERS ||
                    !(f[9].isEmpty() || "registered".equals(f[9]) ||
                    "logged_out".equals(f[9]) || "unknown".equals(f[9]))) return null;
            LuaIdentityQuery result = new LuaIdentityQuery("r", f[1], channel, offset, limit,
                    f[4], f[5], f[6], f[7], f[8], f[9]);
            result.includeState = f.length == 11;
            return result;
        } catch (NumberFormatException invalid) { return null; }
    }

    /** Only local commands can initiate bulk work; a result can advance its own page. */
    boolean permitted(String event, String source, String resultMetadata, String resultToken) {
        boolean sameChannel = channel.equalsIgnoreCase(source);
        if ("command".equals(event)) return "c".equals(kind)?offset==0:source.isEmpty()||sameChannel;
        if ("identity".equals(event) && ("r".equals(kind)||"c".equals(kind)) && sameChannel &&
                token.equals(resultToken)) {
            String[] fields = resultMetadata.split(" ");
            return fields.length == 5 && kind.equals(fields[0]) &&
                    "ok".equals(fields[1]) && Integer.toString(offset).equals(fields[3]) &&
                    offset > 0;
        }
        return "u".equals(kind) && sameChannel && ("message".equals(event) ||
                "join".equals(event) || "part".equals(event) || "quit".equals(event) ||
                "nick".equals(event) || "kick".equals(event) || "ban".equals(event));
    }

    /** A local command authorizes one strictly advancing chain through a
     * finite snapshot. A result can transfer its continuation only once. */
    boolean continues(LuaIdentityQuery previous) {
        if("c".equals(kind)) {
            if(previous==null||!"c".equals(previous.kind)||previous.channelList==null||
                    offset!=previous.expectedNext||offset<=previous.offset||!token.equals(previous.token))return false;
            channelList=previous.channelList;
            previous.channelList=null;previous.expectedNext=-1;
            return true;
        }
        if (previous == null || previous.snapshot == null || offset!=previous.expectedNext ||
                !"r".equals(previous.kind) || offset <= previous.offset ||
                !channel.equalsIgnoreCase(previous.channel) || !token.equals(previous.token) ||
                limit != previous.limit || !nick.equals(previous.nick) || !ident.equals(previous.ident) ||
                !host.equals(previous.host) || !account.equals(previous.account) ||
                !prefix.equals(previous.prefix) || !auth.equals(previous.auth) || includeState != previous.includeState) return false;
        snapshot=previous.snapshot;
        previous.snapshot=null;
        previous.expectedNext=-1;
        return true;
    }

    static final class Result {
        final LuaUserSnapshot users = new LuaUserSnapshot();
        ArrayList<String> channelState; // null = not requested
        LuaChannelSnapshot channels = LuaChannelSnapshot.empty();
        String status = "ok";
        int total, next = -1;
        boolean complete = true;
        String metadata(String kind) {
            return kind + " " + status + " " + total + " " + next + " " + (complete ? 1 : 0);
        }
    }

    private Result unavailable() {
        Result r = new Result();
        r.status = "unavailable"; r.complete = false;
        return r;
    }

    Result execute(ServerConnectionData data) {
        if (data == null) {snapshot=null;channelList=null;return unavailable();}
        try {
            if ("c".equals(kind)) {
                return channels(data);
            }
            if (!data.getSupportList().getSupportedChannelTypes().contains(channel.charAt(0))) {
                snapshot=null;
                return unavailable();
            }
            ChannelData target = data.getJoinedChannelData(channel);
            if ("u".equals(kind)) return point(data, target);
            return roster(data, target);
        } catch (InterruptedException error) {
            snapshot=null;channelList=null;
            Thread.currentThread().interrupt();
            return unavailable();
        } catch (Exception error) {
            snapshot=null;channelList=null;
            return unavailable();
        }
    }

    private Result channels(ServerConnectionData data) {
        if(channelList==null) {
            if(offset!=0)return unavailable();
            channelList=new ChannelListSnapshot(data);
        }
        ChannelListSnapshot current=channelList;
        if(current.connection!=data||System.nanoTime()-current.lastProgress>=IDLE_NANOS) {
            channelList=null;return unavailable();
        }
        Result r=new Result();
        r.total=current.rows.size();r.complete=current.complete;
        r.channels=LuaChannelSnapshot.page(current.rows,offset);
        if(r.channels.truncated) {
            expectedNext=offset+r.channels.names.size();
            r.next=expectedNext;current.lastProgress=System.nanoTime();
        } else {
            expectedNext=-1;channelList=null;
        }
        return r;
    }

    private Result point(ServerConnectionData data, ChannelData target) throws Exception {
        Result r = new Result();
        // Do not create a user record for arbitrary unobserved nicknames.
        String observedNick = data.getIdentityCache().sharedMemberNick(channel, nick);
        if (observedNick == null) {
            r.status = "not_observed"; r.complete = false;
            return r;
        }
        UUID id = data.getUserInfoApi().getUser(observedNick, null, null, null, null).get().getUUID();
        ChannelData.Member member = target.getMember(id);
        String observed = data.getUserInfoApi().getUsersNicks(
                Collections.singletonList(id), null, null).get().get(id);
        if (member == null || observed == null ||
                !data.getSupportList().getCaseMapping().equals(nick, observed)) {
            r.status = "not_observed"; r.complete = false;
            return r;
        }
        String[] row = entry(data, member, observed, false);
        if (row == null) return unavailable();
        addRow(r.users, row);
        r.total = 1;
        r.complete = !row[2].isEmpty() && !row[3].isEmpty() && !row[4].isEmpty();
        return r;
    }

    private Result roster(ServerConnectionData data, ChannelData target) throws Exception {
        Result r = new Result();
        if(snapshot!=null) {
            if(snapshot.connection!=data||snapshot.channel!=target||
                    System.nanoTime()-snapshot.lastProgress>=IDLE_NANOS) {
                snapshot=null;
                return unavailable();
            }
            return deliverPage(r);
        }
        if (includeState && offset == 0) {
            r.channelState = new ArrayList<>();
            for (String[] row : target.snapshotObservedModes(64, 2048)) {
                if (valid(row[0], 8) && valid(row[1], 512) && valid(row[2], 32))
                    Collections.addAll(r.channelState, row);
            }
        }
        int count = target.getMemberCount();
        List<ChannelData.Member> members = target.getMemberSnapshot(MAX_SCAN);
        r.complete = members.size() == count && data.getIdentityCache().membershipTrackingComplete();
        ArrayList<String[]> matches = new ArrayList<>();
        IRCCaseMapping mapping = data.getSupportList().getCaseMapping();
        for (int start = 0; start < members.size(); start += BATCH) {
            List<ChannelData.Member> batch = members.subList(start, Math.min(start + BATCH, members.size()));
            List<UUID> ids = new ArrayList<>(batch.size());
            for (ChannelData.Member m : batch) ids.add(m.getUserUUID());
            Map<UUID, String> names = data.getUserInfoApi().getUsersNicks(ids, null, null).get();
            for (ChannelData.Member member : batch) {
                String[] row = entry(data, member, names.get(member.getUserUUID()), false);
                if (row == null) { r.complete = false; continue; }
                int match = matches(row, mapping);
                if (match < 0) r.complete = false;
                else if (match == 1) matches.add(row);
            }
        }
        matches.sort(Comparator.comparing((String[] row) -> row[0].toLowerCase(Locale.ROOT))
                .thenComparing(row -> row[0]));
        // A snapshot describes the capture, not changing live membership
        // during delivery. Detect an incomplete initial collection as before.
        if(target.getMemberCount()!=count)r.complete=false;
        snapshot=new RosterSnapshot(data,target,matches,r.complete);
        for(int i=0;i<Math.min(offset,matches.size());i++)matches.set(i,null);
        return deliverPage(r);
    }

    private Result deliverPage(Result r) {
        RosterSnapshot current=snapshot;
        r.complete=current.complete;
        r.total=current.rows.size();
        int end=Math.min(r.total,offset+limit);
        for(int i=offset;i<end;i++) {
            addRow(r.users,current.rows.get(i));
            // Retain only undelivered values, not previously returned identities.
            current.rows.set(i,null);
        }
        if(end<r.total) {
            expectedNext=end;
            r.next=end;
            current.lastProgress=System.nanoTime();
        } else {
            expectedNext=-1;
            snapshot=null;
        }
        r.users.truncated=r.next>=0||!r.complete;
        return r;
    }

    // 1: match; 0: definitely not; -1: filter cannot be evaluated from observations.
    int matches(String[] row, IRCCaseMapping mapping) {
        if (!nick.isEmpty() && !mapping.equals(nick, row[0])) return 0;
        if (!prefix.isEmpty() && !row[1].contains(prefix)) return 0;
        boolean unknown = false;
        String[] wanted = {ident, host, account};
        for (int i = 0; i < wanted.length; i++) {
            if (wanted[i].isEmpty()) continue;
            String actual = row[i + 2];
            if (actual.isEmpty()) { unknown = true; continue; }
            if (!(i == 0 ? wanted[i].equals(actual) : wanted[i].equalsIgnoreCase(actual))) return 0;
        }
        if (!auth.isEmpty()) {
            String actual = row[4];
            if (actual.isEmpty()) {
                if (!"unknown".equals(auth)) unknown = true;
            } else if ("unknown".equals(auth) ||
                    ("registered".equals(auth) && "*".equals(actual)) ||
                    ("logged_out".equals(auth) && !"*".equals(actual))) return 0;
        }
        return unknown ? -1 : 1;
    }

    private static void addRow(LuaUserSnapshot users, String[] row) {
        for (int i = 0; i < LuaUserSnapshot.FIELDS; i++) users.fields.add(row[i]);
        users.realnames.add(row[5]);
    }

    /** Single serializer for observed roster rows. The synchronous API retains
     * its historical token/character constraints, but shares the IPC byte
     * budget and account-state semantics with the paginated path. */
    static String[] entry(ServerConnectionData data,ChannelData.Member member,String nick,boolean legacy) {
        if(nick==null||nick.isEmpty()||!valid(nick,95)||
                (legacy&&!legacyToken(nick,64,95)))return null;
        String prefix=member.getNickPrefixes()==null?"":member.getNickPrefixes().toString();
        IrcIdentityCache.Identity i=data.getIdentityCache().get(nick);
        String ident=i==null?"":i.ident,host=i==null?"":i.host,acct=account(i);
        String[] row={nick,rosterField(prefix,16,31,legacy),rosterField(ident,64,95,legacy),
                rosterField(host,192,255,legacy),rosterField(acct,64,95,legacy),
                !legacy&&i!=null&&valid(i.realname,256)?"1"+i.realname:""};
        return row;
    }

    static boolean legacyToken(String text,int maxChars,int maxBytes) {
        return text!=null&&!text.isEmpty()&&text.length()<=maxChars&&valid(text,maxBytes)&&
                text.indexOf(' ')<0&&text.indexOf(',')<0;
    }

    private static String rosterField(String text,int chars,int bytes,boolean legacy) {
        return legacy?(legacyToken(text,chars,bytes)?text:""):safe(text,bytes);
    }

    /**
     * Bounded point lookups of raw message tokens, not a roster snapshot.
     * Only positive same-channel observations, no user creation or network requests.
     * The wire rows carry the exact token spelling, no additional identity fields.
     */
    static LuaUserSnapshot mentions(ServerConnectionData data, String channel,
                                    String sender, String text) {
        LuaUserSnapshot out = new LuaUserSnapshot();
        if (data == null || channel == null || channel.isEmpty() || text == null ||
                !data.getSupportList().getSupportedChannelTypes().contains(channel.charAt(0)))
            return out;
        IrcIdentityCache cache = data.getIdentityCache();
        IRCCaseMapping mapping = data.getSupportList().getCaseMapping();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        // The event's bounded text is the input, not a fixed word count.
        // Keep only verified mentions within the existing IPC row capacity.
        for (String token : text.split("\\s+")) {
            String candidate = token.replaceFirst("[,:;.!?]+$", "");
            if (candidate.isEmpty() || candidate.length() > 64 ||
                    !valid(candidate, 95) || mapping.equals(candidate, sender) ||
                    !seen.add(candidate)) continue;
            String observed = cache.sharedMemberNick(channel, candidate);
            if (observed != null && mapping.equals(candidate, observed)) {
                if(out.fields.size()>=LuaUserSnapshot.MAX_USERS*LuaUserSnapshot.FIELDS) {
                    out.truncated=true;
                    break;
                }
                Collections.addAll(out.fields, candidate, "", "", "", "");
            }
        }
        return out;
    }

    /** Capture the actual message's immutable sender fields before posting to the worker. */
    static String[] sender(ServerConnectionData data, String channel, MessageSenderInfo sender) {
        if (data == null || sender == null || sender.getUserUUID() == null) return null;
        try {
            if (channel == null || channel.isEmpty() ||
                    !data.getSupportList().getSupportedChannelTypes().contains(channel.charAt(0))) return null;
            ChannelData target = data.getJoinedChannelData(channel);
            String ident = safe(sender.getUser(), 95), host = safe(sender.getHost(), 255);
            IrcIdentityCache.Identity observed = data.getIdentityCache().get(sender.getNick());
            String realname = observed != null && observed.realname != null && !ident.isEmpty() && !host.isEmpty() &&
                    ident.equals(observed.ident) && host.equalsIgnoreCase(observed.host) &&
                    valid(observed.realname, 256) ? "1" + observed.realname : "";
            if (sender.hasLiveIdentityObservation()) {
                if (!sender.wasLiveChannelMember()) return null;
                String prefix = sender.getNickPrefixes() == null ? "" :
                        safe(sender.getNickPrefixes().toString(), 31);
                return new String[]{ident, host, prefix, safe(sender.getObservedAccount(), 95),
                        valid(sender.getObservedRealname(), 256) ? "1" + sender.getObservedRealname() : ""};
            }
            ChannelData.Member member = target.getMember(sender.getUserUUID());
            if (member == null) return null; // Never imply an absent user's privilege is known.
            IrcIdentityCache.Identity i = data.getIdentityCache().get(sender.getNick());
            String acct = i != null && !ident.isEmpty() && !host.isEmpty() &&
                    ident.equals(i.ident) && host.equalsIgnoreCase(i.host) ? account(i) : "";
            String prefix = sender.getNickPrefixes() == null ?
                    (member.getNickPrefixes() == null ? "" : safe(member.getNickPrefixes().toString(), 31)) :
                    safe(sender.getNickPrefixes().toString(), 31);
            return new String[]{ident, host, prefix, acct, realname};
        } catch (Exception unavailable) { return null; }
    }

    private static String account(IrcIdentityCache.Identity i) {
        return i == null ? "" : i.account != null ? safe(i.account, 95) : i.accountKnown ? "*" : "";
    }

    static boolean valid(String value, int cap) {
        if (value == null || value.getBytes(StandardCharsets.UTF_8).length > cap) return false;
        for (int i = 0; i < value.length(); i++)
            if (Character.isISOControl(value.charAt(i))) return false;
        return true;
    }

    private static String safe(String value, int cap) { return valid(value, cap) ? value : ""; }
}
