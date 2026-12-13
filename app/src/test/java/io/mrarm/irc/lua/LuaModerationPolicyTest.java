package io.mrarm.irc.lua;

import org.junit.Test;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.dto.NickPrefixList;
import io.mrarm.irc.dialog.OperatorCommandComposer;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class LuaModerationPolicyTest {
    private static final String SERVER = "2598f719-dfb6-4bad-a69c-ff78cecb9315";
    private LuaScriptStore.Script script(boolean users, boolean moderate) {
        return new LuaScriptStore.Script("0a14a509-49e4-4d79-8884-9504e76a252f", "approved.lua", "hash", java.util.Collections.singletonList(SERVER),
                true, false, users, moderate, false, "");
    }

    @Test public void moderationNeedsSeparateConsentAndExactTarget() {
        assertFalse(LuaModerationPolicy.scoped(script(false, false), SERVER,
                "#channel", "command", "#channel", true));
        assertTrue(LuaModerationPolicy.scoped(script(false, true), SERVER,
                "#channel", "command", "#channel", true));
        assertFalse(LuaModerationPolicy.scoped(script(false, true), SERVER,
                "#channel", "command", "#other", true));
        assertFalse(LuaModerationPolicy.scoped(script(false, true), SERVER,
                "#channel", "timer", "#channel", true));
        assertFalse(LuaModerationPolicy.scoped(script(false, true), SERVER,
                "Nick", "command", "Nick", true));
        assertFalse(LuaModerationPolicy.scoped(script(false, true), "other",
                "#channel", "command", "#channel", true));
    }

    @Test public void whoRequiresIndependentUserReadConsentAndLocalCommand() {
        assertTrue(LuaModerationPolicy.scoped(script(true, false), SERVER,
                "#room", "command", "#room", false));
        assertFalse(LuaModerationPolicy.scoped(script(false, true), SERVER,
                "#room", "command", "#room", false));
        assertFalse(LuaModerationPolicy.scoped(script(true, false), SERVER,
                "#room", "join", "#room", false));
    }

    @Test public void untrustedTokensCannotBecomeIrcParameters() {
        assertFalse(LuaModerationPolicy.validNick("evil\r\nMODE #test +o evil"));
        assertFalse(LuaModerationPolicy.validNick("#channel"));
        assertFalse(LuaModerationPolicy.validNick("a,b"));
        assertTrue(LuaModerationPolicy.validNick("NormalNick"));
        assertFalse(LuaModerationPolicy.validReason("a\nb"));
        assertFalse(LuaModerationPolicy.validReason("hi\001VERSION"));
        assertTrue(LuaModerationPolicy.validReason("A short reason"));
        assertTrue(LuaModerationPolicy.validBanHost("masked.example"));
        assertFalse(LuaModerationPolicy.validBanHost("*"));
        assertFalse(LuaModerationPolicy.validBanHost("host\r\n"));
        assertFalse(LuaModerationPolicy.permittedMode("+b"));
        assertFalse(LuaModerationPolicy.permittedMode("+q"));
        assertTrue(LuaModerationPolicy.permittedMode("+o"));
        assertTrue(LuaModerationPolicy.permittedMode("-v"));
    }

    @Test public void ircCaseMappingPreventsSelfModerationUnderRfc1459() {
        assertTrue(LuaModerationPolicy.isSelf(IRCCaseMapping.RFC1459,
                "Operator{", "Operator["));
        assertTrue(LuaModerationPolicy.isSelf(IRCCaseMapping.RFC1459,
                "Operator|", "Operator\\"));
        assertTrue(LuaModerationPolicy.isSelf(IRCCaseMapping.RFC1459,
                "Operator~", "Operator^"));
        assertFalse(LuaModerationPolicy.isSelf(IRCCaseMapping.STRICT_RFC1459,
                "Operator~", "Operator^"));
        assertFalse(LuaModerationPolicy.isSelf(IRCCaseMapping.ASCII,
                "Operator{", "Operator["));
        assertTrue(LuaModerationPolicy.isSelf(IRCCaseMapping.ASCII,
                "operator", "OPERATOR"));
    }

    @Test public void liveModerationGateRejectsLostOperatorOrTarget() {
        assertTrue(LuaModerationPolicy.liveTargetAllowed(
                true, true, true, false, "OtherNick"));
        assertFalse(LuaModerationPolicy.liveTargetAllowed(
                false, true, true, false, "OtherNick"));
        assertFalse(LuaModerationPolicy.liveTargetAllowed(
                true, false, true, false, "OtherNick"));
        assertFalse(LuaModerationPolicy.liveTargetAllowed(
                true, true, false, false, "OtherNick"));
        assertFalse(LuaModerationPolicy.liveTargetAllowed(
                true, true, true, true, "OtherNick"));
        assertFalse(LuaModerationPolicy.liveTargetAllowed(
                true, true, true, false, "OtherNick\r\nMODE"));
    }

    @Test public void automaticPunishmentSkipsAllPrivilegedOrUnknownUsers() {
        assertTrue(LuaModerationPolicy.unprivilegedTarget(
                new NickWithPrefix("regular", new NickPrefixList(""))));
        assertFalse(LuaModerationPolicy.unprivilegedTarget(
                new NickWithPrefix("operator", new NickPrefixList("@"))));
        assertFalse(LuaModerationPolicy.unprivilegedTarget(
                new NickWithPrefix("voice", new NickPrefixList("+"))));
        // NAMES parses an ordinary, unprefixed nickname as a null prefix list.
        assertTrue(LuaModerationPolicy.unprivilegedTarget(
                new NickWithPrefix("ordinary", null)));
        assertFalse(LuaModerationPolicy.unprivilegedTarget(null));
    }

    @Test public void automaticEffectsRequireOriginalMembershipAndObservedIdentity() {
        Object token=new Object();
        String[] capture={"ident","host.example","","Account","","network","RFC1459","0",""};
        assertTrue(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","HOST.EXAMPLE","account",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,new Object(),capture,"ident","host.example","account",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(null,null,capture,"ident","host.example","account",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,capture,"other","host.example","account",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","other.example","account",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example","other",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example",null,false));
        capture[3]="*";
        assertTrue(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example",null,true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example",null,false));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example","account",true));
        capture[3]="";
        assertTrue(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example",null,false));
        assertTrue(LuaModerationPolicy.sameObservedSender(token,token,capture,"ident","host.example","account",true));
        assertFalse(LuaModerationPolicy.sameObservedSender(token,token,null,"ident","host.example","account",true));
    }

    @Test public void v4VoiceExceptionDoesNotApplyToLegacyOrHigherPrefixes() {
        LuaScriptStore.Script v4 = new LuaScriptStore.Script("0a14a509-49e4-4d79-8884-9504e76a252f", "automod_v4.lua", "hash", java.util.Collections.singletonList(SERVER),
                true, false, true, true, false, "");
        NickWithPrefix voice = new NickWithPrefix("voice", new NickPrefixList("+"));
        assertTrue(LuaModerationPolicy.v4VoiceTarget(v4, voice));
        assertFalse(LuaModerationPolicy.v4VoiceTarget(script(true, true), voice));
        assertFalse(LuaModerationPolicy.v4VoiceTarget(v4,
                new NickWithPrefix("halfop", new NickPrefixList("%"))));
        assertFalse(LuaModerationPolicy.v4VoiceTarget(v4,
                new NickWithPrefix("op", new NickPrefixList("@+"))));
        assertFalse(LuaModerationPolicy.v4VoiceTarget(v4, null));
        assertTrue(LuaModerationPolicy.validObservedAccount("account", true));
        assertFalse(LuaModerationPolicy.validObservedAccount("account", false));
        assertFalse(LuaModerationPolicy.validObservedAccount("*", true));
    }

    @Test public void blacklistOverrideRequiresVerifiedCurrentSenderAccount() {
        LuaScriptStore.Script approved = script(true, true);
        assertTrue(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "VoiceNick", "voicenick",
                "registered", "REGISTERED", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                script(false, true), SERVER, "message", "Nick", "Nick",
                "registered", "registered", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                script(true, false), SERVER, "message", "Nick", "Nick",
                "registered", "registered", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, "different-network", "message", "Nick", "Nick",
                "registered", "registered", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "command", "Nick", "Nick",
                "registered", "registered", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "sender", "other",
                "registered", "registered", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "Nick", "Nick",
                "registered", "other-account", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "Nick", "Nick",
                "registered", null, true, IRCCaseMapping.ASCII));
        assertTrue(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "Nick", "Nick",
                "*", null, true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "Nick", "Nick",
                "*", null, false, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "Nick", "Nick",
                "*", "registered", true, IRCCaseMapping.ASCII));
        assertFalse(LuaModerationPolicy.blacklistOverrideAllowed(
                approved, SERVER, "message", "Nick", "Nick",
                "acc\r\nMODE", "acc\r\nMODE", true, IRCCaseMapping.ASCII));
    }

    @Test public void ejectFromChannelOrServerTabRequiresExplicitCommandAndBothConsents() {
        assertTrue(LuaModerationPolicy.scopedEject(script(true, true), SERVER,
                "#room", "command", "#room"));
        assertTrue(LuaModerationPolicy.scopedEject(script(true, true), SERVER,
                "", "command", "#room"));
        assertFalse(LuaModerationPolicy.scopedEject(script(false, true), SERVER,
                "", "command", "#room"));
        assertFalse(LuaModerationPolicy.scopedEject(script(true, false), SERVER,
                "", "command", "#room"));
        assertFalse(LuaModerationPolicy.scopedEject(script(true, true), SERVER,
                "#other", "command", "#room"));
        assertFalse(LuaModerationPolicy.scopedEject(script(true, true), SERVER,
                "friend", "command", "#room"));
        assertFalse(LuaModerationPolicy.scopedEject(script(true, true), SERVER,
                "", "message", "#room"));
        assertFalse(LuaModerationPolicy.scopedEject(script(true, true), SERVER,
                "", "command", "#room\r\nMODE"));
    }

    @Test public void ejectCanDevoiceButCannotPunishOtherPrivilegedMembers() {
        assertTrue(LuaModerationPolicy.ejectableTarget(
                new NickWithPrefix("voice", new NickPrefixList("+"))));
        assertTrue(LuaModerationPolicy.targetHasVoice(
                new NickWithPrefix("voice", new NickPrefixList("+"))));
        assertTrue(LuaModerationPolicy.ejectableTarget(
                new NickWithPrefix("user", null)));
        assertFalse(LuaModerationPolicy.targetHasVoice(
                new NickWithPrefix("user", null)));
        assertFalse(LuaModerationPolicy.ejectableTarget(
                new NickWithPrefix("op", new NickPrefixList("@"))));
        assertFalse(LuaModerationPolicy.ejectableTarget(
                new NickWithPrefix("op-voice", new NickPrefixList("@+"))));
        assertFalse(LuaModerationPolicy.ejectableTarget(null));
    }

    @Test public void revisedHostAcceptsAllSafeObservedHostFormats() {
        assertEquals("*net.vodafone.it", LuaModerationPolicy.revisedHost(
                "SimosNap-u0sqs9net.vodafone.it"));
        assertEquals("*45.67.89", LuaModerationPolicy.revisedHost("123.45.67.89"));
        assertNull(LuaModerationPolicy.revisedHost("123.456.789.012"));
        assertEquals("*.example.com", LuaModerationPolicy.revisedHost(
                "user.example.com"));
        assertEquals("example.com", LuaModerationPolicy.revisedHost("example.com"));
        assertEquals("SimosNap-unknowncloak.example.com", LuaModerationPolicy.revisedHost(
                "SimosNap-unknowncloak.example.com"));
        assertEquals("*subs.proxad.net", LuaModerationPolicy.revisedHost(
                "SimosNap-nf6d8gsubs.proxad.net"));
        assertEquals("*subs.proxad.net", LuaModerationPolicy.revisedHost(
                "SimosNap-4blrs9subs.proxad.net"));
        assertEquals("*.1234.5678.IP", LuaModerationPolicy.revisedHost(
                "SimosNap-abcd.1234.5678.IP"));
        assertEquals("*.37.IP", LuaModerationPolicy.revisedHost("SimosNap-a1b2c3.37.IP"));
        assertEquals("*.100.37.IP", LuaModerationPolicy.revisedHost("SimosNap-a1b2c3.100.37.IP"));
        assertEquals("*.npn.100.37.IP", LuaModerationPolicy.revisedHost("SimosNap-a3i.npn.100.37.IP"));
        assertEquals("*.37.ip", LuaModerationPolicy.revisedHost("simosnap-ABcd.37.ip"));
        assertEquals("SimosNap-abcd.IP", LuaModerationPolicy.revisedHost("SimosNap-abcd.IP"));
        assertEquals("*.m325.2ae2.043e.2a0e.IP", LuaModerationPolicy.revisedHost(
                "SimosNap-kajq4n.m325.2ae2.043e.2a0e.IP"));
        assertEquals("SimosNap-abcdef.other.example", LuaModerationPolicy.revisedHost(
                "SimosNap-abcdef.other.example"));
        assertEquals("SimosNap-abcdsubs.proxad.net", LuaModerationPolicy.revisedHost(
                "SimosNap-abcdsubs.proxad.net"));
        assertEquals("2001:db8::1", LuaModerationPolicy.revisedHost("2001:db8::1"));
        assertEquals("custom-vhost", LuaModerationPolicy.revisedHost("custom-vhost"));
        assertNull(LuaModerationPolicy.revisedHost("bad:extban"));
        assertNull(LuaModerationPolicy.revisedHost("2001:::1"));
        assertNull(LuaModerationPolicy.revisedHost("*.example.com"));
        assertNull(LuaModerationPolicy.revisedHost(null));
        assertNull(LuaModerationPolicy.revisedHost("evil\r\nMODE #room +o attacker"));
    }

    @Test public void ejectHostRestrictionsAreScopedAndTimeLimited() {
        OperatorCommandComposer.Dialect insp =
                new OperatorCommandComposer.Dialect(",NmUR", "");
        List<String> masks = LuaModerationPolicy.timedEjectHostMasks(
                insp, "*net.vodafone.it");
        assertEquals(Arrays.asList(
                "N:*!*@*net.vodafone.it",
                "m:U:*!*@*net.vodafone.it"), masks);
        assertEquals("6h", LuaModerationPolicy.EJECT_HOST_DURATION);
        assertEquals("TBAN #room 6h N:*!*@*net.vodafone.it",
                insp.timedCommand("#room", LuaModerationPolicy.EJECT_HOST_DURATION,
                        masks.get(0)));
        assertEquals("TBAN #room 6h m:U:*!*@*net.vodafone.it",
                insp.timedCommand("#room", LuaModerationPolicy.EJECT_HOST_DURATION,
                        masks.get(1)));
        assertEquals(Arrays.asList("N:*!*@*45.67.89", "m:U:*!*@*45.67.89"),
                LuaModerationPolicy.timedEjectHostMasks(insp, "*45.67.89"));

        assertEquals(Arrays.asList("N:*!*@2001:db8::1", "m:U:*!*@2001:db8::1"),
                LuaModerationPolicy.timedEjectHostMasks(insp, "2001:db8::1"));
        assertEquals(Arrays.asList("N:*!*@*subs.proxad.net",
                "m:U:*!*@*subs.proxad.net"),
                LuaModerationPolicy.timedEjectHostMasks(insp,
                        LuaModerationPolicy.revisedHost("SimosNap-nf6d8gsubs.proxad.net")));

        assertEquals(Arrays.asList("N:*!*@*.37.IP","m:U:*!*@*.37.IP"),
                LuaModerationPolicy.timedEjectHostMasks(insp,
                        LuaModerationPolicy.revisedHost("SimosNap-a1b2c3.37.IP")));

        // Do not fall back to global +N or an ordinary permanent host ban.
        assertNull(LuaModerationPolicy.timedEjectHostMasks(
                new OperatorCommandComposer.Dialect(",mUR", ""), "*net.vodafone.it"));
        assertNull(LuaModerationPolicy.timedEjectHostMasks(
                new OperatorCommandComposer.Dialect(",NUR", ""), "*net.vodafone.it"));
        assertNull(LuaModerationPolicy.timedEjectHostMasks(
                new OperatorCommandComposer.Dialect(",NmR", ""), "*net.vodafone.it"));
        assertNull(LuaModerationPolicy.timedEjectHostMasks(
                new OperatorCommandComposer.Dialect(null, null), "*net.vodafone.it"));
        assertNull(LuaModerationPolicy.timedEjectHostMasks(insp, null));
        assertNull(LuaModerationPolicy.timedEjectHostMasks(
                insp, "*net.vodafone.it\r\nMODE #room +N"));
    }

    @Test public void whoisContinuationRequiresSameObservedMask() {
        assertTrue(LuaModerationPolicy.whoisMatchesKnownMask(null, null, "ident", "2001:db8::1"));
        assertTrue(LuaModerationPolicy.whoisMatchesKnownMask("ident", null, "ident", "vhost"));
        assertFalse(LuaModerationPolicy.whoisMatchesKnownMask("old", null, "new", "vhost"));
        assertFalse(LuaModerationPolicy.whoisMatchesKnownMask(null, "old", "ident", "new"));
        assertFalse(LuaModerationPolicy.whoisMatchesKnownMask(null, null, "ident", "*"));
        assertTrue(LuaModerationPolicy.sameWhoisMask("ident", "Host.EXAMPLE", "ident", "host.example"));
        assertFalse(LuaModerationPolicy.sameWhoisMask("ident", "host.example", "other", "host.example"));
        assertFalse(LuaModerationPolicy.sameWhoisMask("ident", "host.example", "ident", "other.example"));
        assertFalse(LuaModerationPolicy.sameWhoisMask(null, "host.example", "ident", "host.example"));
        assertFalse(LuaModerationPolicy.sameWhoisMask("ident", "host.example", "ident", null));
    }

    @Test public void realMaskEjectIsSeparateAndFailsClosed() {
        OperatorCommandComposer.Dialect insp =
                new OperatorCommandComposer.Dialect(",NmURa", "");
        List<String> masks = LuaModerationPolicy.timedEjectRealMasks(
                insp, "*net.vodafone.it", "[*/U] SimosNap Webchat User");
        assertEquals(Arrays.asList(
                "N:a:*!*@*net.vodafone.it+[?/U]?SimosNap?Webchat?User",
                "m:U:a:*!*@*net.vodafone.it+[?/U]?SimosNap?Webchat?User"), masks);
        assertTrue(LuaModerationPolicy.validRealMaskCommands("#room", masks));
        List<String> proxad = LuaModerationPolicy.timedEjectRealMasks(insp,
                LuaModerationPolicy.revisedHost("SimosNap-4blrs9subs.proxad.net"),
                "[*/U] SimosNap Webchat User");
        assertEquals(Arrays.asList(
                "N:a:*!*@*subs.proxad.net+[?/U]?SimosNap?Webchat?User",
                "m:U:a:*!*@*subs.proxad.net+[?/U]?SimosNap?Webchat?User"), proxad);
        assertTrue(LuaModerationPolicy.validRealMaskCommands("#room", proxad));
        List<String> shortIp=LuaModerationPolicy.timedEjectRealMasks(insp,
                LuaModerationPolicy.revisedHost("SimosNap-a1b2c3.37.IP"),"SimosNap Webchat User");
        assertEquals(Arrays.asList("N:a:*!*@*.37.IP+SimosNap?Webchat?User",
                "m:U:a:*!*@*.37.IP+SimosNap?Webchat?User"),shortIp);
        assertTrue(LuaModerationPolicy.validRealMaskCommands("#room",shortIp));
        assertNull(LuaModerationPolicy.timedEjectRealMasks(insp, "*net.vodafone.it", null));
        assertNull(LuaModerationPolicy.timedEjectRealMasks(insp, "*net.vodafone.it", "   "));
        assertNull(LuaModerationPolicy.timedEjectRealMasks(insp, "*net.vodafone.it", "***"));
        assertNull(LuaModerationPolicy.timedEjectRealMasks(insp, "*net.vodafone.it", "Bad\r\nMODE"));
        assertNull(LuaModerationPolicy.timedEjectRealMasks(
                new OperatorCommandComposer.Dialect(",NmUR", ""), "*net.vodafone.it", "Black"));
        assertEquals(Arrays.asList("N:*!*@*net.vodafone.it", "m:U:*!*@*net.vodafone.it"),
                LuaModerationPolicy.timedEjectHostMasks(insp, "*net.vodafone.it"));
    }

    @Test public void revokedPermissionDisablesExistingScriptActions() {
        LuaScriptStore.Script disabled = new LuaScriptStore.Script("0a14a509-49e4-4d79-8884-9504e76a252f", "approved.lua", "hash", java.util.Collections.singletonList(SERVER),
                false, false, true, true, false, "");
        assertFalse(LuaModerationPolicy.scoped(disabled, SERVER,
                "#room", "command", "#room", true));
    }
}
