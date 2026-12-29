package io.mrarm.irc;

import io.mrarm.chatlib.android.storage.PrivateHistoryScope;

/** A history view alone is insufficient unless authorization is mutual. */
final class PrivateOpenIdentity {
    static boolean same(PrivateHistoryScope current, PrivateHistoryScope previous) {
        return current != null && previous != null
                && !current.owner.startsWith("session/") && !previous.owner.startsWith("session/")
                && current.visibleOwners.contains(previous.owner)
                && previous.visibleOwners.contains(current.owner);
    }

    static boolean sameVerifiedLivePeer(PrivateHistoryScope target, PrivateHistoryScope candidate,
                                        Object observedSession, Object currentSession) {
        return observedSession != null && observedSession == currentSession
                && same(target, candidate);
    }
    private PrivateOpenIdentity() {}
}
