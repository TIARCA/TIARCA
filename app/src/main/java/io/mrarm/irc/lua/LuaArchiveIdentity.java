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

    /** Coordinator worker only. A partial component may authorize only the actual observed node. */
    String resolve(Context context, String[] captured, String nick, long eventSeconds) {
        long generation = IdentityArchive.generation();
        long revision = IdentityArchive.moderationRevision();
        String missing = unavailable(generation, revision);
        long now = System.currentTimeMillis();
        if (captured == null ||
                captured.length != CAPTURE_FIELDS ||
                !Long.toString(generation).equals(captured[7]) ||
                eventSeconds < now / 1000 - 300 || eventSeconds > now / 1000 + 300) return missing;
        try {
            IdentityRecognition.Sample observation = new IdentityRecognition.Sample(
                    captured[5], IRCCaseMapping.valueOf(captured[6]), nick,
                    captured[0], captured[1], captured[3], now, captured[8]);
            if (!observation.valid() || IdentityRecognition.keys(observation).isEmpty()) return missing;
            IdentityArchive archive = IdentityArchive.get(context);
            synchronized (archive) {
                if (generation != IdentityArchive.generation() ||
                        revision != IdentityArchive.moderationRevision()) return missing;
                // The passive writer may not have delivered this observation
                // yet (or may be disabled). Refresh the actual alias/account
                // without refreshing unrelated aliases or doing network I/O.
                long node=archive.ensureModerationObservation(observation,generation);
                if(node==0)return missing;
                IdentityArchive.Candidates component = archive.related(node, now, LIMIT);
                if (!component.ids.contains(node)) return missing;
                String instance = archive.archiveInstance();
                if (instance == null) return missing;
                // Never export a partial set as a complete component: unrelated
                // or suppressed history must not be inherited. The actual live
                // node remains usable even when the component cannot fit IPC.
                String ids = component.complete ? componentIds(node, component.ids) : null;
                int flags = ids == null ? DIRECT_ONLY : 0;
                if (ids == null) ids = Long.toString(node);
                if(generation!=IdentityArchive.generation()||
                        revision!=IdentityArchive.moderationRevision()) return missing;
                return "native|" + generation + "|" + revision + "|" + instance + "|" +
                        node + "|" + flags + "|" + ids;
            }
        } catch (RuntimeException unavailable) {
            return missing;
        }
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
