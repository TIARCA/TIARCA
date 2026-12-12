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
    private static final int LIMIT = 64;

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

    /** Coordinator worker only. No partial component or account anchor can authorize a history transfer. */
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
                long node = archive.findObservationNode(observation);
                // The passive writer coalesces for 200 ms. For a live, keyed
                // message only, ensure its exact observation exists before the
                // watchdog sees it. The same tuple is deduplicated by the archive.
                // No network requests and no writes on the IRC/UI callback.
                if (node == 0) {
                    if (!archive.recordLiveRecognition(new IdentityRecognition.Event(observation), generation)) return missing;
                    node = archive.findObservationNode(observation);
                    if (node == 0) return missing;
                }
                IdentityArchive.Candidates component = archive.related(node, now, LIMIT);
                if (!component.complete || !component.ids.contains(node)) return missing;
                String instance = archive.archiveInstance();
                if (instance == null) return missing;
                // Legacy root migration is permitted only for an active, unblocked
                // exact account or host+ident membership of this observation.
                IdentityArchive.MembershipPage page = archive.inspectMemberships(node, now, LIMIT);
                int flags = 0;
                if (page.complete) for (IdentityArchive.Membership m : page.rows) {
                    if (m.blocked || m.other != 0) continue;
                    for (IdentityRecognition.Key key : IdentityRecognition.keys(observation)) {
                        if(!key.kind.name().equals(m.kind)||!key.value.equals(m.key))continue;
                        if ("ACCOUNT".equals(m.kind)) flags |= 1;
                        if ("HOST_IDENT".equals(m.kind)) flags |= 2;
                    }
                }
                String encoded = encode(generation, node, 0, component.ids);
                if (!encoded.startsWith("ok|") || generation != IdentityArchive.generation() ||
                        revision != IdentityArchive.moderationRevision()) return missing;
                return "native|" + generation + "|" + revision + "|" + instance + "|" +
                        node + "|" + flags + "|" + encoded.substring(encoded.lastIndexOf('|') + 1);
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

    private static String status(String value, long generation) {
        return value + "|" + generation + "|0|0|";
    }

    static String encode(long generation, long node, long account, List<Long> ids) {
        if (node <= 0 || ids.isEmpty() || ids.size() > LIMIT || !ids.contains(node))
            return status("incomplete", generation);
        for (Long id : ids) if (id == null || id <= 0) return status("incomplete", generation);
        ArrayList<Long> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        StringBuilder out = new StringBuilder("ok|").append(generation).append('|')
                .append(node).append('|').append(account).append('|');
        boolean first = true;
        for (Long id : sorted) {
            if (!first) out.append(',');
            first = false;
            out.append(id);
        }
        return out.toString();
    }
}
