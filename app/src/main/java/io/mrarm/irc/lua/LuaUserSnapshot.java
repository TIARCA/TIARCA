package io.mrarm.irc.lua;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

import io.mrarm.chatlib.NoSuchChannelException;
import io.mrarm.chatlib.irc.ChannelData;
import io.mrarm.chatlib.irc.ServerConnectionData;

/** Main-process, bounded, consent-gated IRC roster (not a WHO live request). */
final class LuaUserSnapshot {
    static final int MAX_USERS = 128;
    static final int FIELDS = 5; // nick, prefix, ident, host, account

    final ArrayList<String> fields = new ArrayList<>();
    final ArrayList<String> realnames = new ArrayList<>(); // optional, one encoded value per v2 row
    boolean truncated;

    static LuaUserSnapshot capture(ServerConnectionData data, String channel) {
        return capture(data, channel, null);
    }

    /** Include the event sender even if the joined channel has over 128 users. */
    static LuaUserSnapshot capture(ServerConnectionData data, String channel,
                                   String sender) {
        LuaUserSnapshot out = new LuaUserSnapshot();
        if (data == null || channel == null || channel.isEmpty() ||
                !data.getSupportList().getSupportedChannelTypes().contains(channel.charAt(0)))
            return out;
        try {
            ChannelData target = data.getJoinedChannelData(channel);
            out.truncated = target.getMemberCount() > MAX_USERS;
            List<ChannelData.Member> members = target.getMemberSnapshot(MAX_USERS);
            if (LuaIdentityQuery.legacyToken(sender, 64, 95)) {
                // Read only the current channel's actual member. Never synthesize
                // privileges from an identity cache or an absent user.
                UUID senderId = data.getUserInfoApi()
                        .getUser(sender, null, null, null, null).get().getUUID();
                ChannelData.Member origin = target.getMember(senderId);
                if (origin != null && !members.contains(origin)) {
                    if (members.size() >= MAX_USERS)
                        members.remove(members.size() - 1);
                    members.add(0, origin);
                }
            }
            ArrayList<UUID> ids = new ArrayList<>();
            for (ChannelData.Member m : members) ids.add(m.getUserUUID());
            Map<UUID, String> nicks = data.getUserInfoApi().getUsersNicks(
                    ids, null, null).get();
            List<String[]> entries = new ArrayList<>();
            for (ChannelData.Member member : members) {
                String[] row=LuaIdentityQuery.entry(data,member,nicks.get(member.getUserUUID()),true);
                if(row!=null)entries.add(row);
            }
            entries.sort(Comparator.comparing(v -> v[0].toLowerCase(java.util.Locale.ROOT)));
            for (String[] entry : entries)
                for(int i=0;i<FIELDS;i++)out.fields.add(entry[i]);
        } catch (NoSuchChannelException | ExecutionException | RuntimeException ignored) {
            // The channel parted or the local roster was temporarily unavailable.
            out.fields.clear();
            out.truncated = false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.fields.clear();
            out.truncated = false;
        }
        return out;
    }

}
