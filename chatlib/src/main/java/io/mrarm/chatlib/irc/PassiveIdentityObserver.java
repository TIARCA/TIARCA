package io.mrarm.chatlib.irc;

/** Passive, opt-in application observer. No message bodies or extra server requests. */
public interface PassiveIdentityObserver {
    default boolean enabled() { return true; }
    void observe(IRCCaseMapping mapping, String nick, String ident, String host, String account,
                 String newNick, String newIdent, String newHost, String newAccount,
                 String transition, long receivedAt);

    /** Optional GECOS from the same raw server observation. Existing observers may ignore it. */
    default void observe(IRCCaseMapping mapping, String nick, String ident, String host, String account,
                         String newNick, String newIdent, String newHost, String newAccount,
                         String transition, long receivedAt, String realname) {
        observe(mapping, nick, ident, host, account, newNick, newIdent, newHost, newAccount,
                transition, receivedAt);
    }
}
