package io.mrarm.irc.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class ComposerTargetGuardTest {
    @Test public void stablePagePermitsItsOwnDraftOnly() {
        assertTrue(ComposerTargetGuard.canSend(true, true, true, "Marylean", "Marylean"));
        assertFalse(ComposerTargetGuard.canSend(true, true, true, "Marylean", "Other"));
        assertFalse(ComposerTargetGuard.canSend(true, true, true, "Marylean", null));
    }
    @Test public void transitionOrStaleChildNeverSendsEvenIfNamesMatch() {
        assertFalse(ComposerTargetGuard.canSend(false, true, true, "PVT", "PVT"));
        assertFalse(ComposerTargetGuard.canSend(true, false, true, "PVT", "PVT"));
        assertFalse(ComposerTargetGuard.canSend(true, true, false, "PVT", "PVT"));
    }
    @Test public void serverStatusIsAnExplicitStableDestination() {
        assertTrue(ComposerTargetGuard.canSend(true, true, true, null, null));
        assertFalse(ComposerTargetGuard.canSend(true, true, false, null, null));
        assertFalse(ComposerTargetGuard.canSend(true, true, true, null, "PVT"));
    }
    @Test public void centeredServerCannotAuthorizeChannelSend(){
        assertFalse(ComposerTargetGuard.matchesPage(1,0,"#amicizia",null));
        assertFalse(ComposerTargetGuard.matchesPage(1,1,"#amicizia",null));
        assertTrue(ComposerTargetGuard.matchesPage(1,1,"#amicizia","#amicizia"));
    }
}
