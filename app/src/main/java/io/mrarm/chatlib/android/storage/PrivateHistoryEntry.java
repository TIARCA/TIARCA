package io.mrarm.chatlib.android.storage;

/** Aggregate of actual stored history rows, not a second identity record. Shared by public and private history administration. */
public final class PrivateHistoryEntry {
    public final String owner, nick;
    public final long lastMessage, messages, bytes;
    public final java.util.Set<String> aliases;
    public PrivateHistoryEntry(String owner,String nick,long lastMessage,long messages,long bytes) {
        this(owner,nick,lastMessage,messages,bytes,nick.isEmpty()?java.util.Collections.emptySet():java.util.Collections.singleton(nick));
    }
    private PrivateHistoryEntry(String owner,String nick,long lastMessage,long messages,long bytes,java.util.Set<String> aliases) {
        this.owner=owner;this.nick=nick;this.lastMessage=lastMessage;
        this.aliases=java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(aliases));
        this.messages=messages;this.bytes=bytes;
    }
    public PrivateHistoryEntry combine(PrivateHistoryEntry other) {
        if(!owner.equals(other.owner))throw new IllegalArgumentException("Different owners");
        java.util.Set<String> names=new java.util.LinkedHashSet<>(aliases);names.addAll(other.aliases);
        return new PrivateHistoryEntry(owner,other.lastMessage>=lastMessage&&!other.nick.isEmpty()?other.nick:nick,
                Math.max(lastMessage,other.lastMessage),messages+other.messages,bytes+other.bytes,names);
    }
}
