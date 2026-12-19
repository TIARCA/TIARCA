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
    private PrivateOpenIdentity() {}
}
