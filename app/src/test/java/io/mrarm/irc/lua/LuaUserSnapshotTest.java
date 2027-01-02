package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.Collections;
import java.util.UUID;
import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickPrefixList;
import io.mrarm.chatlib.irc.ChannelData;
import io.mrarm.chatlib.irc.ServerConnectionData;
import io.mrarm.chatlib.user.SimpleUserInfoApi;
import static org.junit.Assert.*;

public final class LuaUserSnapshotTest {
    @Test public void observedFieldsKeepUnknownAndLogoutDistinct() throws Exception {
        ServerConnectionData data = new ServerConnectionData();
        SimpleUserInfoApi api = new SimpleUserInfoApi();
        data.setUserInfoApi(api);
        data.onChannelJoined("#alpha");
        UUID id = api.resolveUser("alice", null, null, null, null).get();
        ChannelData.Member member = new ChannelData.Member(id, new ModeList("o"), new NickPrefixList("@"));
        data.getJoinedChannelData("#alpha").setMembers(Collections.singletonList(member));
        data.getIdentityCache().note("alice", "ident", "host.example", "account");
        assertArrayEquals(new String[]{"alice","@","ident","host.example","account",""},
                LuaIdentityQuery.entry(data,member,"alice"));
        data.getIdentityCache().clear();
        assertArrayEquals(new String[]{"alice","@","","","",""},
                LuaIdentityQuery.entry(data,member,"alice"));
        data.getIdentityCache().note("alice","ident","host.example","0");
        assertEquals("*",LuaIdentityQuery.entry(data,member,"alice")[4]);
        data.getIdentityCache().note("alice",null,null,"Registered");
        assertEquals("Registered",LuaIdentityQuery.entry(data,member,"alice")[4]);
        data.getIdentityCache().note("alice",null,null,"*");
        assertEquals("*",LuaIdentityQuery.entry(data,member,"alice")[4]);
        assertNull(LuaIdentityQuery.entry(data,member,"é".repeat(48)));
        assertNull(LuaIdentityQuery.entry(data,member,"bad\nnick"));
    }

    @Test public void mentionProjectionCannotExposePrivateTabsOrUnknownMembers() {
        ServerConnectionData data = new ServerConnectionData();
        data.onChannelJoined("#room");
        data.getIdentityCache().memberJoined("#room","Alice");
        assertEquals(java.util.Arrays.asList("Alice","","","",""),
                LuaIdentityQuery.mentions(data,"#room","Bob","Alice: hello stranger").fields);
        assertTrue(LuaIdentityQuery.mentions(data,"Alice","Bob","Alice").fields.isEmpty());
        assertTrue(LuaIdentityQuery.mentions(data,"#other","Bob","Alice").fields.isEmpty());
        assertTrue(LuaIdentityQuery.mentions(null,"#room","Bob","Alice").fields.isEmpty());
    }
}
