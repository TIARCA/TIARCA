package io.mrarm.chatlib.android.storage;

/** Aggregate of actual stored private rows, not a second identity record. */
public final class PrivateHistoryEntry {
    public final String owner, nick;
    public final long lastMessage, messages, bytes;
    public PrivateHistoryEntry(String owner,String nick,long lastMessage,long messages,long bytes) {
        this.owner=owner;this.nick=nick;this.lastMessage=lastMessage;
        this.messages=messages;this.bytes=bytes;
    }
    public PrivateHistoryEntry combine(PrivateHistoryEntry other) {
        if(!owner.equals(other.owner))throw new IllegalArgumentException("Different owners");
        return new PrivateHistoryEntry(owner,other.lastMessage>=lastMessage&&!other.nick.isEmpty()?other.nick:nick,
                Math.max(lastMessage,other.lastMessage),messages+other.messages,bytes+other.bytes);
    }
}
