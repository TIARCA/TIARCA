package io.mrarm.irc.chat;

import java.util.Objects;

/** Pure guard shared by keyboard and button sends. Null is the explicit server page. */
final class ComposerTargetGuard {
    private ComposerTargetGuard() {}

    static boolean matchesPage(long expected,long visible,String selected,String displayed){
        return expected==visible&&Objects.equals(selected,displayed);
    }

    static boolean canSend(boolean idle, boolean tabMatches, boolean pageMatches,
                           String selected, String composer) {
        return idle && tabMatches && pageMatches && Objects.equals(selected, composer);
    }
}
