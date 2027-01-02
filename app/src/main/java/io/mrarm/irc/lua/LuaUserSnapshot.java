package io.mrarm.irc.lua;

import java.util.ArrayList;

/** A page of explicitly requested users or verified message mention tokens. */
final class LuaUserSnapshot {
    static final int MAX_USERS = 128;
    static final int FIELDS = 5; // nick, prefix, ident, host, account

    final ArrayList<String> fields = new ArrayList<>();
    final ArrayList<String> realnames = new ArrayList<>();
    boolean truncated;
}
