package io.mrarm.irc.dialog;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;
import static io.mrarm.irc.dialog.OperatorCommandComposer.*;

public class OperatorCommandComposerTest {
    private State state() {
        State s = new State();
        s.channel = "#canale";
        s.nick = "nickname";
        s.ident = "ident";
        s.host = "host";
        s.account = "account";
        return s;
    }

    private Dialect insp() { return new Dialect(",mNuURGrjza", "R"); }
    private Action ban(char acting, char matching, String duration) {
        return Action.ban(Target.HOST, acting, matching, false, duration);
    }

    @Test public void archivedValuesProduceOnlyExactMasks() {
        assertEquals("Marco!*@*",archiveMask(0,"Marco"));
        assertEquals("*!ident@*",archiveMask(1,"ident"));
        assertEquals("*!*@host.example",archiveMask(2,"host.example"));
        assertEquals("Marco!ident@host.example",archiveMask(4,"Marco!ident@host.example"));
        assertNull(archiveMask(0,"Mar*"));
        assertNull(archiveMask(1,"id?nt"));
        assertNull(archiveMask(2,"host.example\nMODE #x +o attacker"));
        assertNull(archiveMask(4,"Marco!*@host.example"));
        assertNull(archiveMask(4,"Marco!ident@host.example extra"));
    }

    @Test public void modeButtonsDescribeNextActionIncludingQueuedChanges() {
        State s = state();
        s.currentModes.put('v', true);
        s.currentModes.put('o', false);
        assertEquals("-v", nextMode(s, Collections.emptyList(), 'v'));
        assertEquals("+o", nextMode(s, Collections.emptyList(), 'o'));
        assertEquals("+v", nextMode(s, Collections.singletonList(Action.mode("-v")), 'v'));
        assertEquals("-o", nextMode(s, Collections.singletonList(Action.mode("+o")), 'o'));
        assertEquals("-v", nextMode(s, Arrays.asList(Action.mode("-v"), Action.mode("+v")), 'v'));
        assertNull(nextMode(s, Collections.singletonList(Action.kick("reason")), 'v'));
        assertNull(nextMode(s, Collections.emptyList(), 'q'));
        assertTrue(s.currentModes.get('v'));
    }

    @Test public void quickKickBanUsesSelectedReasonDurationAndOrder() {
        Action draft=ban('\0','\0',"3h");
        assertEquals(Arrays.asList("KICK #canale nickname :no annunci","TBAN #canale 3h *!*@host"),
                buildSequence(state(),insp(),quickActions(true,true,"no annunci",draft)).commands);
        assertEquals(Arrays.asList("KICK #canale nickname :no hot","MODE #canale +b *!*@host"),
                buildSequence(state(),insp(),quickActions(true,true,"no hot",ban('\0','\0',""))).commands);
        assertSame(draft,quickActions(false,true,"ignored",draft).get(0));
    }

    @Test public void explicitIndependentActionsPreserveOrder() {
        State s = state();
        s.currentModes.put('v', true);
        assertEquals(Arrays.asList("MODE #canale -v nickname", "KICK #canale nickname :reason",
                "MODE #canale +b R:account", "MODE #canale +b U:*!*@host"),
                buildSequence(s, insp(), Arrays.asList(Action.mode("-v"), Action.kick("reason"),
                        ban('\0', 'R', ""), ban('\0', 'U', ""))).commands);
        assertEquals(Arrays.asList("MODE #canale +b m:U:*!*@host",
                "MODE #canale +b u:U:*!*@host", "MODE #canale +b N:U:*!*@host"),
                buildSequence(s, insp(), Arrays.asList(ban('m','U',""), ban('u','U',""), ban('N','U',""))).commands);
    }

    @Test public void separateMatchingRestrictionsAndDurations() {
        State s = state();
        s.matchingValues.put('G', "IT");
        assertEquals(Arrays.asList("TBAN #canale 3h m:U:*!*@host", "MODE #canale +b N:G:IT"),
                buildSequence(s, insp(), Arrays.asList(ban('m','U',"3h"), ban('N','G',""))).commands);
    }

    @Test public void unrealNamedAccountAndMinutesWithoutBroadeningUnauth() {
        Dialect unreal = new Dialect("~,quiet,nickchange,account,country,time", "account");
        assertEquals(Collections.singletonList("MODE #canale +b ~time:180:~quiet:~account:account"),
                buildSequence(state(), unreal, Collections.singletonList(ban('m','R',"3h"))).commands);
        assertNotNull(buildSequence(state(), unreal, Collections.singletonList(ban('\0','U',""))).error);
        Action explicit = new Action(Kind.BAN, Target.CUSTOM, '\0', 'U', false, "", "", "", "", "*!*@*");
        assertEquals(Collections.singletonList("MODE #canale +b ~account:0"),
                buildSequence(state(), unreal, Collections.singletonList(explicit)).commands);
    }

    @Test public void unsupportedExtbanFailsClosedAndRulesArePortable() {
        assertTrue(buildSequence(state(), new Dialect(null, null), Arrays.asList(
                Action.kick("reason"), ban('m','\0',""))).commands.isEmpty());
        assertTrue(ban('N','a',"6h").portable());
        assertFalse(new Action(Kind.BAN, Target.CUSTOM, '\0','\0',false,"","","","","*!*@host").portable());
        assertFalse(new Action(Kind.BAN, Target.HOST, '\0','r',false,"","literal","","","").portable());
        assertNotNull(buildSequence(state(), insp(), Collections.nCopies(21, ban('\0','\0',""))).error);
    }

    @Test public void orderedIndependentRealMaskActionsAndDurations() {
        OperatorCommandComposer.State s = state();
        s.host = "SimosNap-abcdef.37.IP";
        s.realname = "A B";
        OperatorCommandComposer.Dialect d = new OperatorCommandComposer.Dialect(",NmUaR", "R");
        OperatorCommandComposer.Result result = OperatorCommandComposer.buildSequence(s, d, Arrays.asList(
                OperatorCommandComposer.Action.ban(OperatorCommandComposer.Target.REDUCED_HOST, 'N', 'a', false, "6h"),
                OperatorCommandComposer.Action.ban(OperatorCommandComposer.Target.HOST, 'm', 'a', true, "15m"),
                OperatorCommandComposer.Action.kick("reason"),
                OperatorCommandComposer.Action.ban(OperatorCommandComposer.Target.NICK, '\0', '\0', false, "")));
        assertNull(result.error);
        assertEquals(Arrays.asList("TBAN #canale 6h N:a:*!*@*.37.IP+A?B",
                "TBAN #canale 15m m:U:a:*!*@SimosNap-abcdef.37.IP+A?B",
                "KICK #canale nickname :reason", "MODE #canale +b nickname!*@*"), result.commands);
    }

    @Test public void killUsesObservedAccountAndVoice() {
        OperatorCommandComposer.State s = state();
        s.realname = "A B";
        s.currentModes.put('v', true);
        OperatorCommandComposer.Result result = OperatorCommandComposer.buildKill(s,
                new OperatorCommandComposer.Dialect(",NmUaR", "R"), true, "reason");
        assertNull(result.error);
        assertEquals(Arrays.asList("TBAN #canale 6h N:a:*!*@host+A?B",
                "TBAN #canale 6h m:U:a:*!*@host+A?B", "MODE #canale -v nickname",
                "KICK #canale nickname :reason", "MODE #canale +b R:account",
                "MODE #canale +b nickname!*@*", "MODE #canale +b account!*@*"), result.commands);
    }

    @Test public void incompleteRealMaskDoesNotEmitEarlierKick() {
        OperatorCommandComposer.State s = state();
        OperatorCommandComposer.Result result = OperatorCommandComposer.buildSequence(s,
                new OperatorCommandComposer.Dialect(",NmUaR", "R"), Arrays.asList(
                        OperatorCommandComposer.Action.kick("reason"),
                        OperatorCommandComposer.Action.ban(OperatorCommandComposer.Target.HOST, 'N', 'a', false, "6h")));
        assertNotNull(result.error);
        assertTrue(result.commands.isEmpty());
    }

    @Test public void unsupportedNestedExtbanFailsClosed() {
        OperatorCommandComposer.State s = state();
        s.realname = "A B";
        OperatorCommandComposer.Result result = OperatorCommandComposer.buildSequence(s,
                new OperatorCommandComposer.Dialect(",NmaR", "R"), Arrays.asList(
                        OperatorCommandComposer.Action.ban(OperatorCommandComposer.Target.HOST, 'm', 'a', true, "6h")));
        assertNotNull(result.error);
        assertTrue(result.commands.isEmpty());
    }

    @Test public void preservesManualPreviewOrderAndRestrictsChannel() {
        OperatorCommandComposer.Result parsed = OperatorCommandComposer.parsePreview(
                "/kick #canale nickname :messaggio\n/mode #canale +b *!*@host", "#canale");
        assertNull(parsed.error);
        assertEquals(Arrays.asList("kick #canale nickname :messaggio",
                "mode #canale +b *!*@host"), parsed.commands);
        assertNotNull(OperatorCommandComposer.parsePreview(
                "/mode #altro +b *!*@host", "#canale").error);
        assertNotNull(OperatorCommandComposer.parsePreview(
                "/join #canale", "#canale").error);
        assertNotNull(OperatorCommandComposer.parsePreview(
                "/mode #canale +b *!*@host\rBAD", "#canale").error);
    }
}
