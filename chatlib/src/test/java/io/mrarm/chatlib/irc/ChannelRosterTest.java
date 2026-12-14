package io.mrarm.chatlib.irc;

import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickPrefixList;
import io.mrarm.chatlib.message.SimpleMessageStorageApi;
import io.mrarm.chatlib.user.SimpleUserInfoApi;
import org.junit.Test;
import java.util.Arrays;
import java.util.UUID;
import static org.junit.Assert.*;

public class ChannelRosterTest {
    @Test public void repeatedJoinKeepsOneMemberAndItsPrivilegesAcrossNickChange() throws Exception {
        ServerConnectionData connection = new ServerConnectionData();
        SimpleUserInfoApi users = new SimpleUserInfoApi();
        connection.setUserInfoApi(users);
        connection.setMessageStorageApi(new SimpleMessageStorageApi());
        UUID id = users.resolveUser("First", "ident", "host", null, null).get();
        connection.onChannelJoined("#test");
        ChannelData channel = connection.getJoinedChannelData("#test");
        channel.addMember(new ChannelData.Member(id, new ModeList("v"), new NickPrefixList("+")));
        channel.addMember(new ChannelData.Member(id, null, null));
        assertEquals(1, channel.getMemberCount());
        assertEquals("+", channel.getMember(id).getNickPrefixes().toString());
        users.setUserNick(id, "Second", null, null).get();
        assertEquals("Second", channel.getMembersAsNickPrefixList().get(0).getNick());
        assertEquals("+", channel.getMembersAsNickPrefixList().get(0).getNickPrefixes().toString());
        channel.removeMember(channel.getMember(id));
        assertEquals(0, channel.getMemberCount());
        assertNull(channel.getMember(id));
        assertFalse(users.getUser(id, null, null).get().getChannels().contains("#test"));
    }

    @Test public void repeatedNamesUsesOneCurrentRowPerUuidAndDropsAbsentMembers() throws Exception {
        ServerConnectionData connection = new ServerConnectionData();
        SimpleUserInfoApi users = new SimpleUserInfoApi();
        connection.setUserInfoApi(users);
        connection.setMessageStorageApi(new SimpleMessageStorageApi());
        UUID a = users.resolveUser("A", "ident", "host", null, null).get();
        UUID b = users.resolveUser("B", "ident", "host", null, null).get();
        connection.onChannelJoined("#test");
        ChannelData channel = connection.getJoinedChannelData("#test");
        ChannelData.Member old = new ChannelData.Member(a, null, null);
        ChannelData.Member latest = new ChannelData.Member(a, new ModeList("o"), new NickPrefixList("@"));
        channel.setMembers(Arrays.asList(old, new ChannelData.Member(b, null, null)));
        channel.setMembers(Arrays.asList(old, latest));
        assertEquals(1, channel.getMemberCount());
        assertSame(latest, channel.getMember(a));
        assertEquals("@", channel.getMembersAsNickPrefixList().get(0).getNickPrefixes().toString());
        assertTrue(users.getUser(a, null, null).get().getChannels().contains("#test"));
        assertFalse(users.getUser(b, null, null).get().getChannels().contains("#test"));
        channel.removeMember(old);
        assertEquals(0, channel.getMemberCount());
        assertNull(channel.getMember(a));
    }
    @Test public void rosterSnapshotCannotModifyAuthoritativeMembers() throws Exception {
        ServerConnectionData connection = new ServerConnectionData();
        SimpleUserInfoApi users = new SimpleUserInfoApi();
        connection.setUserInfoApi(users);
        UUID a = users.resolveUser("A", null, null, null, null).get();
        UUID b = users.resolveUser("B", null, null, null, null).get();
        connection.onChannelJoined("#test");
        ChannelData channel = connection.getJoinedChannelData("#test");
        ChannelData.Member first = new ChannelData.Member(a, null, null);
        channel.addMember(first);
        channel.addMember(new ChannelData.Member(b, null, null));
        channel.getMembers().clear();
        assertEquals(2, channel.getMemberCount());
        assertSame(first, channel.getMemberSnapshot(1).get(0));
        assertTrue(channel.getMemberSnapshot(0).isEmpty());
        assertSame(first, channel.getMember(a));
    }

    @Test public void userPresenceIsProjectedFromCurrentJoinedRoster() throws Exception {
        ServerConnectionData connection = new ServerConnectionData();
        SimpleUserInfoApi users = new SimpleUserInfoApi();
        connection.setUserInfoApi(users);
        UUID id = users.resolveUser("Alice", null, null, null, null).get();
        connection.onChannelJoined("#one");
        connection.onChannelJoined("#two");
        ChannelData.Member member = new ChannelData.Member(id, null, null);
        connection.getJoinedChannelData("#one").addMember(member);
        connection.getJoinedChannelData("#two").addMember(member);
        io.mrarm.chatlib.user.UserInfo before = users.getUser(id, null, null).get();
        assertEquals(2, before.getChannels().size());
        connection.onChannelLeft("#one");
        assertEquals(java.util.Collections.singleton("#two"), users.getUser(id, null, null).get().getChannels());
        assertEquals(2, before.getChannels().size());
        connection.getJoinedChannelData("#two").setMembers(java.util.Collections.emptyList());
        assertTrue(users.getUser(id, null, null).get().getChannels().isEmpty());
        assertNull(connection.getIdentityCache().membershipToken("Alice"));
    }
}
