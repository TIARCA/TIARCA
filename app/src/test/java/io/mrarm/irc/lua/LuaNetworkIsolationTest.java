package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickPrefixList;
import io.mrarm.chatlib.irc.ChannelData;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.chatlib.user.SimpleUserInfoApi;

import static org.junit.Assert.*;

/** Two independent network caches, including a same-named IRC channel. */
public class LuaNetworkIsolationTest {
    private static final String A = "2598f719-dfb6-4bad-a69c-ff78cecb9315";
    private static final String B = "22d1fa48-7d17-4cab-a34c-88d63cd9885a";
    private static final String SCRIPT = "0a14a509-49e4-4d79-8884-9504e76a252f";

    private static LuaIdentityQuery.Result roster(ServerConnectionData data, String channel) {
        return LuaIdentityQuery.parse(channel, String.join("\t", "r", "token", "0", "100",
                "", "", "", "", "", "")).execute(data);
    }

    private static LuaIdentityQuery.Result channels(ServerConnectionData data) {
        return LuaIdentityQuery.parse("", "c\ttoken").execute(data);
    }

    @Test public void identicalChannelAndNickOnTwoNetworksKeepSeparateRosters()
            throws Exception {
        ServerConnectionData first = new ServerConnectionData();
        ServerConnectionData second = new ServerConnectionData();
        SimpleUserInfoApi aUsers = new SimpleUserInfoApi();
        SimpleUserInfoApi bUsers = new SimpleUserInfoApi();
        first.setUserInfoApi(aUsers);
        second.setUserInfoApi(bUsers);
        first.onChannelJoined("#shared");
        first.onChannelJoined("#only-a");
        second.onChannelJoined("#shared");
        second.onChannelJoined("#only-b");

        UUID aId = aUsers.resolveUser("Sam", null, null, null, null).get();
        UUID bId = bUsers.resolveUser("Sam", null, null, null, null).get();
        first.getJoinedChannelData("#shared").setMembers(
                Collections.singletonList(new ChannelData.Member(aId,
                        new ModeList("o"), new NickPrefixList("@"))));
        second.getJoinedChannelData("#shared").setMembers(
                Collections.singletonList(new ChannelData.Member(bId,
                        new ModeList(""), new NickPrefixList(""))));
        first.getIdentityCache().memberJoined("#shared", "Sam");
        second.getIdentityCache().memberJoined("#shared", "Sam");
        first.getIdentityCache().note("Sam", "a", "alpha.example", "aAccount");
        second.getIdentityCache().note("Sam", "b", "beta.example", "bAccount");

        assertEquals(Arrays.asList("#only-a", "#shared"),
                channels(first).channels.names);
        assertEquals(Arrays.asList("#only-b", "#shared"),
                channels(second).channels.names);

        LuaUserSnapshot fromA = roster(first, "#shared").users;
        LuaUserSnapshot fromB = roster(second, "#shared").users;
        assertEquals(Arrays.asList("Sam", "@", "a", "alpha.example", "aAccount"),
                fromA.fields);
        assertEquals(Arrays.asList("Sam", "", "b", "beta.example", "bAccount"),
                fromB.fields);
        assertEquals("unavailable", roster(first, "#only-b").status);
        assertEquals("unavailable", roster(second, "#only-a").status);
        assertEquals(0, roster(first, "#only-b").users.fields.size());
        assertEquals(0, roster(second, "#only-a").users.fields.size());

        // Clearing a disconnected network does not flush the other cache.
        first.getIdentityCache().clear();
        assertEquals("", roster(first, "#shared").users.fields.get(3));
        assertEquals("beta.example",
                roster(second, "#shared").users.fields.get(3));
    }

    @Test public void sendWhoAndModerationCannotCrossApprovedNetwork() {
        LuaScriptStore.Script script = new LuaScriptStore.Script(SCRIPT, "one-network.lua", "digest", java.util.Collections.singletonList(A),
                true, true, true, true, false, "");
        assertTrue(LuaActionPolicy.permitsSend(script, A, "#shared",
                "message", "#shared", "Hello"));
        assertFalse(LuaActionPolicy.permitsSend(script, B, "#shared",
                "message", "#shared", "Hello"));
        assertTrue(LuaModerationPolicy.scoped(script, A, "#shared",
                "command", "#shared", false));
        assertTrue(LuaModerationPolicy.scoped(script, A, "#shared",
                "command", "#shared", true));
        assertFalse(LuaModerationPolicy.scoped(script, B, "#shared",
                "command", "#shared", false));
        assertFalse(LuaModerationPolicy.scoped(script, B, "#shared",
                "command", "#shared", true));
        assertFalse(LuaModerationPolicy.scoped(script, A, "#shared",
                "command", "#only-b", true));
    }
}
