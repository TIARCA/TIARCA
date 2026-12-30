package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class IrcIdentityCacheTest {
    @Test public void membershipTokenRejectsNickReuseDuringWhois() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.memberJoined("#room", "Alice");
        Object original = cache.membershipToken("#room", "Alice");
        assertNotNull(original);
        cache.note("Alice", "ident", "host", null);
        assertSame(original, cache.membershipToken("#room", "Alice"));
        cache.memberLeft("#room", "Alice");
        assertNull(cache.membershipToken("#room", "Alice"));
        cache.memberJoined("#room", "Alice");
        assertNotSame(original, cache.membershipToken("#room", "Alice"));
        Object second = cache.membershipToken("#room", "Alice");
        cache.rename("Alice", "Other");
        cache.rename("Other", "Alice");
        assertNotSame(second, cache.membershipToken("#room", "Alice"));
        cache.clear();
        assertNull(cache.membershipToken("#room", "Alice"));
    }

    @Test public void privateSessionSurvivesNickChangeButNotReuse() {
        IrcIdentityCache cache=new IrcIdentityCache();
        cache.memberJoined("#room","resilienza");
        Object session=cache.privateSessionToken("resilienza");
        cache.note("resilienza","ident","host",null);
        assertSame(session,cache.privateSessionToken("resilienza"));
        Object auth=cache.membershipToken("resilienza");
        cache.rename("resilienza","resilienza_out");
        assertSame(session,cache.privateSessionToken("resilienza_out"));
        assertNotSame(auth,cache.membershipToken("resilienza_out"));
        cache.note("resilienza_out","ident","host","account");
        assertSame(session,cache.privateSessionToken("resilienza_out"));
        cache.note("resilienza_out","ident","host","other");
        assertNotSame(session,cache.privateSessionToken("resilienza_out"));
        cache.memberJoined("#room","resilienza");
        assertNotSame(session,cache.privateSessionToken("resilienza"));
        cache.clear();
        assertNull(cache.privateSessionToken("resilienza_out"));
    }

    @Test public void membershipTokenInvalidatesUnobservedMaskOrConflictingAccount() {
        IrcIdentityCache cache=new IrcIdentityCache();
        cache.memberJoined("#room","Nick");
        Object initial=cache.membershipToken("Nick");
        cache.note("Nick","ident","host","acct");
        assertSame(initial,cache.membershipToken("Nick"));
        cache.note("Nick","ident","host","other");
        Object second=cache.membershipToken("Nick");
        assertNotSame(initial,second);
        cache.note("Nick","newIdent","host",null);
        assertNotSame(second,cache.membershipToken("Nick"));
    }

    @Test public void normalWhoReplyOnlySetsFieldsThatAreReallyKnown() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.noteNumeric("352", Arrays.asList("me", "#room", "ident", "cloak.host",
                "server", "Alice", "H", "0 test"));
        assertEquals("ident", cache.get("alice").ident);
        assertEquals("cloak.host", cache.get("ALICE").host);
        assertEquals("test", cache.get("alice").realname);
        assertNull(cache.get("alice").account);
        cache.noteNumeric("330", Arrays.asList("me", "Alice", "registered", "logged in"));
        assertEquals("registered", cache.get("Alice").account);
        cache.rename("Alice", "Alice2");
        assertNull(cache.get("Alice"));
        assertEquals("cloak.host", cache.get("alice2").host);
        cache.forget("Alice2");
        assertNull(cache.get("Alice2"));
    }

    @Test public void standardWhoNumericsAreObservedWithoutHandlerCollision()
            throws Exception {
        ServerConnectionData connection = new ServerConnectionData();
        MessageHandler handler = new MessageHandler(connection);
        handler.handleLine(":irc.example 352 me #room ident cloak.host irc.example Alice H :0 Alice");
        assertEquals("ident", connection.getIdentityCache().get("Alice").ident);
        assertEquals("cloak.host", connection.getIdentityCache().get("Alice").host);
        connection.getIdentityCache().expectWhox();
        handler.handleLine(":irc.example 354 me 042 ident2 cloak2 Bob H account2");
        assertEquals("ident2", connection.getIdentityCache().get("Bob").ident);
        assertEquals("cloak2", connection.getIdentityCache().get("Bob").host);
        assertEquals("account2", connection.getIdentityCache().get("Bob").account);
        handler.handleLine(":irc.example 315 me #room :End of WHO");
        connection.getIdentityCache().expectWhox();
        handler.handleLine(":irc.example 354 me 042 ident3 cloak3 Carol H account3 :  Zoë  ");
        assertEquals("  Zoë  ",connection.getIdentityCache().get("Carol").realname);
    }

    @Test public void ircv3AccountEvidenceAndExplicitLogout() throws Exception {
        ServerConnectionData data = new ServerConnectionData();
        assertNotNull(data.getCapabilityManager().getCapability(
                io.mrarm.chatlib.irc.cap.AccountTagCapability.class));
        assertNotNull(data.getCapabilityManager().getCapability(
                io.mrarm.chatlib.irc.cap.ExtendedJoinCapability.class));
        assertNotNull(data.getCapabilityManager().getCapability(
                io.mrarm.chatlib.irc.cap.AccountNotifyCapability.class));
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        MessageHandler handler = new MessageHandler(data);
        handler.handleLine("@account=registered :Alice!ident@host PRIVMSG #room :hello");
        assertEquals("registered", data.getIdentityCache().get("Alice").account);
        handler.handleLine("@account=* :Alice!ident@host PRIVMSG #room :bye");
        assertTrue(data.getIdentityCache().get("Alice").accountKnown);
        assertNull(data.getIdentityCache().get("Alice").account);
        handler.handleLine(":Bob!ident@host JOIN #room accountBob :Real Name");
        assertEquals("accountBob", data.getIdentityCache().get("Bob").account);
        new io.mrarm.chatlib.irc.cap.AccountNotifyCapability().handle(data,
                new MessagePrefix("Bob!ident@host"), "ACCOUNT",
                Arrays.asList("*"), java.util.Collections.emptyMap());
        assertTrue(data.getIdentityCache().get("Bob").accountKnown);
        assertNull(data.getIdentityCache().get("Bob").account);
        handler.handleLine(":Unknown!ident@host PRIVMSG #room :hello");
        assertFalse("Unknown account must never imply logged-out",
                data.getIdentityCache().get("Unknown").accountKnown);
    }

    @Test public void largeRosterDoesNotEvictRecentlyObservedAccounts() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.note("first", "ident", "host.example", "registered");
        for (int i = 0; i < 1024; i++)
            cache.note("guest" + i, "ident", "guest.example", "0");
        assertNotNull("Active channel identities must survive a roster >512", cache.get("first"));
        assertEquals("registered", cache.get("first").account);
        assertTrue(cache.get("guest1023").accountKnown);
        assertNull(cache.get("guest1023").account);
    }

    @Test public void unknownWhoxTokenMustNotPopulateData() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.noteNumeric("354", Arrays.asList("me", "042", "ident", "host",
                "nick", "H", "account"));
        assertNull(cache.get("nick"));
        cache.expectWhox();
        cache.noteNumeric("354", Arrays.asList("me", "other", "ident", "host",
                "nick", "H", "account"));
        assertNull(cache.get("nick"));
        cache.noteNumeric("354", Arrays.asList("me", "042", "ident", "host",
                "nick", "H", "account"));
        assertEquals("account", cache.get("nick").account);
        cache.noteNumeric("354", Arrays.asList("me", "042", "ident", "host",
                "nick", "H", "0"));
        assertNull("Explicit WHOX logged-out state must clear old account",
                cache.get("nick").account);
        cache.clear();
        assertNull(cache.get("nick"));
    }

    @Test public void sharedIdentitySurvivesTransientChurnAndLastPartClearsIt() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.memberJoined("#a", "Alice");
        cache.memberJoined("#b", "ALICE");
        cache.note("Alice", "ident", "host.example", "registered");
        for (int i = 0; i < IrcIdentityCache.MAX_RECENT + 100; i++)
            cache.note("guest" + i, "ident", "guest.example", "*");
        assertEquals("registered", cache.get("Alice").account);
        cache.memberLeft("#A", "alice");
        assertNotNull(cache.get("Alice"));
        cache.channelLeft("#B");
        assertNull(cache.get("Alice"));
    }

    @Test public void completedRosterPromotesAndReconcilesSharedIdentities() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.note("Alice", "ident", "host", "acct");
        cache.replaceChannelMembers("#a", Arrays.asList("Alice", "Bob"));
        cache.note("Bob", "ident", "host", "acct2");
        cache.replaceChannelMembers("#b", Arrays.asList("Bob"));
        cache.replaceChannelMembers("#a", Arrays.asList("Alice", "Charlie"));
        assertEquals("acct", cache.get("Alice").account);
        assertEquals("acct2", cache.get("Bob").account);
        cache.channelLeft("#b");
        assertNull(cache.get("Bob"));
        cache.rename("Alice", "NewAlice");
        assertNull(cache.get("Alice"));
        assertEquals("acct", cache.get("NewAlice").account);
        cache.forget("NewAlice");
        assertNull(cache.get("NewAlice"));
        cache.clear();
        assertTrue(cache.membershipTrackingComplete());
    }

    @Test public void unobservedMaskChangeDoesNotInheritAccountButChghostDoes() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.memberJoined("#a", "Alice");
        cache.note("Alice", "oldident", "old.host", "registered");
        cache.changeHost("Alice", "newident", "new.host");
        assertEquals("registered", cache.get("Alice").account);
        assertEquals("new.host", cache.get("Alice").host);
        cache.note("Alice", "otherident", "other.host", null);
        assertFalse(cache.get("Alice").accountKnown);
        assertNull(cache.get("Alice").account);
        cache.note("Alice", null, null, "*");
        assertTrue(cache.get("Alice").accountKnown);
        assertNull(cache.get("Alice").account);
    }

    @Test public void actualRosterRetainsAllMembersBeyondFormerCapacity() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.memberJoined("#a", "first");
        cache.note("first", "ident", "host", "registered");
        for (int i = 0; i < 17000; i++)
            for (int ch = 0; ch < 4; ch++)
                cache.memberJoined("#room"+ch, "member" + i);
        assertTrue(cache.membershipTrackingComplete());
        assertEquals(4,cache.sharedChannelCount("member16999"));
        assertNotNull(cache.membershipToken("#room3","member16999"));
        assertEquals("registered", cache.get("first").account);
        for(int ch=0;ch<4;ch++)cache.channelLeft("#room"+ch);
        assertEquals(0,cache.sharedChannelCount("member16999"));
        assertNull(cache.membershipToken("member16999"));
        cache.clear();
        assertNull(cache.get("first"));
        assertTrue(cache.membershipTrackingComplete());
    }

    @Test public void realJoinNamesPartAndChghostUpdateIdentityLifecycle() throws Exception {
        ServerConnectionData data = new ServerConnectionData();
        data.setUserNick("me");
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        data.onChannelJoined("#other");
        MessageHandler handler = new MessageHandler(data);
        handler.handleLine(":Bob!ident@host JOIN #room accountBob :Bob");
        handler.handleLine(":Bob!ident@host JOIN #other accountBob :Bob");
        handler.handleLine(":irc.example 353 me = #room :Bob Alice");
        handler.handleLine(":irc.example 366 me #room :End of NAMES");
        io.mrarm.chatlib.irc.cap.ChghostCapability cap = data.getCapabilityManager()
                .getCapability(io.mrarm.chatlib.irc.cap.ChghostCapability.class);
        assertNotNull(cap);
        data.getCommandHandlerList().registerHandler(cap);
        handler.handleLine(":Bob!ident@host CHGHOST ident2 host2");
        assertEquals("host2", data.getIdentityCache().get("Bob").host);
        assertEquals("accountBob", data.getIdentityCache().get("Bob").account);
        handler.handleLine(":Bob!ident2@host2 PART #room :bye");
        assertNotNull(data.getIdentityCache().get("Bob"));
        handler.handleLine(":Bob!ident2@host2 PART #other :bye");
        assertNull(data.getIdentityCache().get("Bob"));

        // A nickname reused after leaving must not inherit an old account,
        // even if an unrelated recent WHOIS had the same visible mask.
        data.getIdentityCache().note("Bob", "ident2", "host2", "oldAccount");
        handler.handleLine(":Bob!ident2@host2 JOIN #room");
        assertFalse(data.getIdentityCache().get("Bob").accountKnown);
        handler.handleLine(":Bob!ident2@host2 JOIN #other newAccount :Bob");
        handler.handleLine(":Op!ident@host KICK #room Bob :bye");
        assertEquals("newAccount", data.getIdentityCache().get("Bob").account);
        handler.handleLine(":Bob!ident2@host2 QUIT :bye");
        assertNull(data.getIdentityCache().get("Bob"));
    }

    @Test public void namesCompletionDoesNotRecreateOldNickAfterRename() throws Exception {
        ServerConnectionData data = new ServerConnectionData();
        data.setUserNick("me");
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        MessageHandler handler = new MessageHandler(data);
        handler.handleLine(":Bob!ident@host JOIN #room accountBob :Bob");
        handler.handleLine(":irc.example 353 me = #room :Bob");
        Object session=data.getIdentityCache().privateSessionToken("Bob");
        java.util.concurrent.atomic.AtomicInteger renames=new java.util.concurrent.atomic.AtomicInteger();
        data.setPrivateNickChangeListener((oldNick,newNick)->{
            assertEquals("Bob",oldNick);
            assertEquals("Bobby",newNick);
            assertSame(session,data.getIdentityCache().privateSessionToken(newNick));
            assertNull(data.getIdentityCache().get(oldNick));
            renames.incrementAndGet();
        });
        handler.handleLine(":Bob!ident@host NICK :Bobby");
        assertEquals(1,renames.get());
        handler.handleLine(":irc.example 366 me #room :End of NAMES");
        for (int i = 0; i < IrcIdentityCache.MAX_RECENT + 10; i++)
            data.getIdentityCache().note("noise" + i, "ident", "host", "*");
        assertNull(data.getIdentityCache().get("Bob"));
        assertEquals("accountBob", data.getIdentityCache().get("Bobby").account);
        data.onChannelLeft("#room");
        assertNull(data.getIdentityCache().get("Bobby"));
    }

    @Test public void oneSharedRecordKeepsSeparateAuthorizationAndPrivateContinuity() {
        IrcIdentityCache cache = new IrcIdentityCache();
        cache.memberJoined("#one", "Alice");
        cache.memberJoined("#two", "Alice");
        cache.note("Alice", "ident", "host", "account");
        IrcIdentityCache.Identity observed = cache.get("Alice");
        Object auth = cache.membershipToken("Alice");
        Object session = cache.privateSessionToken("Alice");
        cache.note("Alice", "ident", "host", "account");
        assertSame(observed, cache.get("Alice"));
        cache.rename("Alice", "NewAlice");
        assertEquals(2, cache.sharedChannelCount("NewAlice"));
        assertEquals("NewAlice", cache.sharedMemberNick("#one", "newalice"));
        assertNotSame(auth, cache.membershipToken("NewAlice"));
        assertSame(session, cache.privateSessionToken("NewAlice"));
        cache.channelLeft("#one");
        assertSame(session, cache.privateSessionToken("NewAlice"));
        cache.channelLeft("#two");
        assertNull(cache.get("NewAlice"));
        assertNull(cache.privateSessionToken("NewAlice"));
    }

    @Test public void liveDeparturesAndJoinsWinOverPendingNames() throws Exception {
        ServerConnectionData data = new ServerConnectionData();
        data.setUserNick("me");
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        MessageHandler handler = new MessageHandler(data);
        handler.handleLine(":irc.example 353 me = #ROOM :Alice Bob Carol");
        handler.handleLine(":alice!id@host PART #room :bye");
        handler.handleLine(":Bob!id@host QUIT :bye");
        handler.handleLine(":Op!id@host KICK #room Carol :bye");
        handler.handleLine(":Dave!id@host JOIN #room");
        handler.handleLine(":irc.example 353 me = #room :Alice Bob Carol Eve");
        handler.handleLine(":irc.example 366 me #room :End of NAMES");
        assertEquals(2, data.getJoinedChannelData("#room").getMemberCount());
        for (String nick : new String[]{"Alice", "Bob", "Carol"})
            assertNull(data.getIdentityCache().membershipToken("#room", nick));
        assertNotNull(data.getIdentityCache().membershipToken("#room", "Dave"));
        assertNotNull(data.getIdentityCache().membershipToken("#room", "Eve"));
    }

    @Test public void selfDepartureCancelsPendingNamesBeforeRejoin() throws Exception {
        ServerConnectionData data = new ServerConnectionData();
        data.setUserNick("me");
        data.setUserInfoApi(new io.mrarm.chatlib.user.SimpleUserInfoApi());
        data.setMessageStorageApi(new io.mrarm.chatlib.message.SimpleMessageStorageApi());
        data.onChannelJoined("#room");
        MessageHandler handler = new MessageHandler(data);
        handler.handleLine(":irc.example 353 me = #room :Old");
        handler.handleLine(":Op!id@host KICK #room me :bye");
        assertTrue(data.getJoinedChannelList().isEmpty());
        handler.handleLine(":me!id@host JOIN #room");
        handler.handleLine(":irc.example 353 me = #room :me New");
        handler.handleLine(":irc.example 366 me #room :End of NAMES");
        assertNull(data.getIdentityCache().membershipToken("Old"));
        assertNotNull(data.getIdentityCache().membershipToken("New"));
        handler.handleLine(":me!id@host PART #room :bye");
        assertTrue(data.getJoinedChannelList().isEmpty());
        assertNull(data.getIdentityCache().membershipToken("New"));
    }
}
