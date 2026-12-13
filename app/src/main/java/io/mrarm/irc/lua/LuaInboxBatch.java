package io.mrarm.irc.lua;

/** Worker-owned range of consecutive durable admissions for one script.
 * A non-inbox serial event seals the range before taking its own slot. */
final class LuaInboxBatch {
    final String script;
    final int epoch;
    final long recoveredThrough;
    long after,through;
    LuaInboxBatch(String script,int epoch,long after,long through,long recoveredThrough) {
        this.script=script;this.epoch=epoch;this.after=after;this.through=through;
        this.recoveredThrough=recoveredThrough;
    }
    boolean contains(long id){return id>after&&id<=through;}
}
