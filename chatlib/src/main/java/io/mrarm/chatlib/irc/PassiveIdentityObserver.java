package io.mrarm.chatlib.irc;

/** Passive, opt-in application observer. No message bodies or extra server requests. */
public interface PassiveIdentityObserver {
    void observe(IRCCaseMapping mapping, String nick, String ident, String host, String account,
                 String newNick, String newIdent, String newHost, String newAccount,
                 String transition, long receivedAt);
}
