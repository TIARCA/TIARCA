package io.mrarm.irc.lua;

import android.content.Context;
import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityRecognition;

/** Single native moderation bridge. Passive collection is optional; live moderation is not a second recognition engine. */
final class LuaArchiveIdentity {
    static final int CAPTURE_FIELDS = 9;
    // Bounded IPC representation, not a condition for moderating an observed sender.
    private static final int LIMIT = 64;
    private static final int DIRECT_ONLY = 4;

    static String[] capture(Context context, String[] sender, String network,
                            IRCCaseMapping mapping) {
        return capture(context,sender,network,mapping,"");
    }

    static String[] capture(Context context,String[] sender,String network,IRCCaseMapping mapping,String scope) {
        if (network == null ||
                network.isEmpty() || mapping == null || sender.length != 5) return sender;
        String[] result = Arrays.copyOf(sender, CAPTURE_FIELDS);
        result[5] = network;
        result[6] = mapping.name();
        result[7] = Long.toString(IdentityArchive.generation());
        result[8] = scope==null?"":scope;
        return result;
    }

    /** Unqueued live path retains its existing timestamp validation. */
    String resolve(Context context,String[] captured,String nick,long eventSeconds) {
        long now=System.currentTimeMillis();
        if(eventSeconds<now/1000-300||eventSeconds>now/1000+300)
            return unavailable(IdentityArchive.generation(),IdentityArchive.moderationRevision());
        return resolveQueued(context,anchor(context,captured,nick,now,eventSeconds));
    }

    /** At durable admission bind the original observation to its native node.
     * The receipt time is local, independent of server-time and queue latency.
     * Never refresh the archive with the dispatch time of an old message. */
    String anchor(Context context,String[] captured,String nick,long receivedAt,long eventSeconds) {
        long generation=IdentityArchive.generation();
        long revision=IdentityArchive.moderationRevision();
        String missing=unavailable(generation,revision);
        if(captured==null||captured.length!=CAPTURE_FIELDS||
                !Long.toString(generation).equals(captured[7])||receivedAt<=0||
                eventSeconds<=0||eventSeconds>receivedAt/1000+300)return missing;
        try {
            IdentityRecognition.Sample observation=new IdentityRecognition.Sample(
                    captured[5],IRCCaseMapping.valueOf(captured[6]),nick,
                    captured[0],captured[1],captured[3],receivedAt,captured[8]);
            if(!observation.valid()||IdentityRecognition.keys(observation).isEmpty())return missing;
            IdentityArchive archive=IdentityArchive.get(context);
            synchronized(archive) {
                if(generation!=IdentityArchive.generation()||revision!=IdentityArchive.moderationRevision())
                    return missing;
                long node=archive.ensureModerationObservation(observation,generation);
                String instance=archive.archiveInstance();
                if(node<=0||instance==null||generation!=IdentityArchive.generation()||
                        revision!=IdentityArchive.moderationRevision())return missing;
                return "native|"+generation+"|"+revision+"|"+instance+"|"+node+"|4|"+node;
            }
        } catch(RuntimeException failure) {return missing;}
    }

    /** Resolve a previously bound node, not a nickname. Recompute relationships
     * from current evidence, and never reuse a cleared archive namespace. */
    String resolveQueued(Context context,String anchor) {
        long generation=IdentityArchive.generation(),revision=IdentityArchive.moderationRevision();
        String missing=unavailable(generation,revision);
        if(anchor==null)return missing;
        String[] f=anchor.split("\\|",-1);
        if(f.length!=7||!"native".equals(f[0])||!Long.toString(generation).equals(f[1])||
                !"4".equals(f[5])||!f[4].equals(f[6]))return missing;
        try {
            long node=Long.parseLong(f[4]);
            if(node<=0)return missing;
            IdentityArchive archive=IdentityArchive.get(context);
            synchronized(archive) {
                if(!f[3].equals(archive.archiveInstance())||generation!=IdentityArchive.generation()||
                        revision!=IdentityArchive.moderationRevision())return missing;
                IdentityArchive.Candidates component=archive.related(node,System.currentTimeMillis(),LIMIT);
                if(!component.ids.contains(node))return missing;
                String ids=component.complete?componentIds(node,component.ids):null;
                int flags=ids==null?DIRECT_ONLY:0;
                if(ids==null)ids=Long.toString(node);
                if(generation!=IdentityArchive.generation()||revision!=IdentityArchive.moderationRevision())
                    return missing;
                return "native|"+generation+"|"+revision+"|"+f[3]+"|"+node+"|"+flags+"|"+ids;
            }
        } catch(RuntimeException failure) {return missing;}
    }

    static String unavailable(long generation, long revision) {
        return "native|" + generation + "|" + revision + "||0|0|";
    }

    static boolean currentNative(Context context, String wire) {
        if (wire == null) return false;
        return wire.startsWith("native|" + IdentityArchive.generation() + "|" +
                IdentityArchive.moderationRevision() + "|");
    }

    /** Host-only expansion of a verified direct-only wire. Never crosses IPC.
     * A stale revision or archive namespace cannot authorize inheritance. */
    static List<Long> fullInfractionNodes(Context context,String wire) {
        if(wire==null)return Collections.emptyList();
        String[] f=wire.split("\\|",-1);
        if(f.length!=7||!"4".equals(f[5])||!f[4].equals(f[6])||
                !currentNative(context,wire))return Collections.emptyList();
        try {
            long node=Long.parseLong(f[4]);
            if(node<=0)return Collections.emptyList();
            IdentityArchive archive=IdentityArchive.get(context);
            synchronized(archive) {
                if(!currentNative(context,wire)||!f[3].equals(archive.archiveInstance()))
                    return Collections.emptyList();
                IdentityArchive.Candidates component=archive.relatedComplete(node,System.currentTimeMillis());
                if(!component.complete||!component.ids.contains(node)||!currentNative(context,wire))
                    return Collections.emptyList();
                return component.ids;
            }
        } catch(RuntimeException failure) {
            return Collections.emptyList();
        }
    }

    /** Diagnostic lookup only, on the coordinator worker after a detection.
     * Failure or stale evidence yields no aliases, never a moderation failure. */
    static List<String> diagnosticAliases(Context context,String wire,String nick,int budget) {
        if (budget<=0 || !currentNative(context,wire)) return Collections.emptyList();
        String[] f=wire.split("\\|",-1);
        if (f.length!=7 || f[3].isEmpty() || "0".equals(f[4])) return Collections.emptyList();
        try {
            long node=Long.parseLong(f[4]);
            IdentityArchive archive=IdentityArchive.get(context);
            synchronized(archive) {
                if (!currentNative(context,wire) || !f[3].equals(archive.archiveInstance()))
                    return Collections.emptyList();
                List<Long> nodes=new ArrayList<>();
                if ("4".equals(f[5])) {
                    if (!f[4].equals(f[6])) return Collections.emptyList();
                    nodes=fullInfractionNodes(context,wire);
                    if (nodes.isEmpty()) nodes=Collections.singletonList(node);
                } else if ("0".equals(f[5])) {
                    for (String id:f[6].split(",")) nodes.add(Long.parseLong(id));
                }
                if (!nodes.contains(node)) return Collections.emptyList();
                List<String> aliases=archive.recentModerationAliases(nodes,nick,System.currentTimeMillis(),budget);
                return currentNative(context,wire)?aliases:Collections.emptyList();
            }
        } catch (RuntimeException unavailable) {
            return Collections.emptyList();
        }
    }

    static String componentIds(long node,List<Long> ids) {
        if(node<=0||ids.isEmpty()||ids.size()>LIMIT||!ids.contains(node))return null;
        for(Long id:ids)if(id==null||id<=0)return null;
        ArrayList<Long> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        StringBuilder out = new StringBuilder();
        boolean first = true;
        for (Long id : sorted) {
            if (!first) out.append(',');
            first = false;
            out.append(id);
        }
        return out.toString();
    }
}
