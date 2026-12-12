package io.mrarm.irc.lua;

import android.content.Context;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.identity.IdentityRecognition;

/**
 * Phase 6 read-only shadow bridge. Observation IDs can expire or be invalidated;
 * account anchors are a separate namespace. A component is NOT a permanent ID.
 * No lookup creates an observation or bypasses a blocked graph membership.
 */
final class LuaArchiveIdentity {
    static final int CAPTURE_FIELDS = 9;
    private static final long SAMPLE_INTERVAL_MS = 2000;
    private static final int LIMIT = 64;
    private long nextSample;

    static String[] capture(Context context, String[] sender, String network,
                            IRCCaseMapping mapping) {
        return capture(context,sender,network,mapping,"");
    }

    static String[] capture(Context context,String[] sender,String network,IRCCaseMapping mapping,String scope) {
        if (scope==null || !IdentityArchiveSettings.isEnabled(context) || network == null ||
                network.isEmpty() || mapping == null || sender.length != 5) return sender;
        String[] result = Arrays.copyOf(sender, CAPTURE_FIELDS);
        result[5] = network;
        result[6] = mapping.name();
        result[7] = Long.toString(IdentityArchive.generation());
        result[8] = scope;
        return result;
    }

    /** Coordinator worker only. At most one bounded query per two seconds. */
    String sample(Context context, String[] captured, String nick, long eventSeconds) {
        long elapsed = SystemClock.elapsedRealtime();
        if (elapsed < nextSample) return null;
        nextSample = elapsed + SAMPLE_INTERVAL_MS;
        long generation = IdentityArchive.generation();
        long now = System.currentTimeMillis();
        if (!IdentityArchiveSettings.isEnabled(context) ||
                !Long.toString(generation).equals(captured[7]) ||
                eventSeconds < now / 1000 - 300 || eventSeconds > now / 1000 + 300) return null;
        try {
            IdentityRecognition.Sample observation = new IdentityRecognition.Sample(
                    captured[5], IRCCaseMapping.valueOf(captured[6]), nick,
                    captured[0], captured[1], captured[3], now, captured[8]);
            if (!observation.valid() || IdentityRecognition.keys(observation).isEmpty()
                    || !IdentityArchive.exists(context))
                return status("missing", generation);
            IdentityArchive archive = IdentityArchive.get(context);
            synchronized (archive) {
                if (generation != IdentityArchive.generation() ||
                        !IdentityArchiveSettings.isEnabled(context)) return null;
                long node = archive.findObservationNode(observation);
                if (node == 0) return status("missing", generation);
                IdentityArchive.Candidates component = archive.related(node, now, LIMIT);
                if (!component.complete || !component.ids.contains(node))
                    return status("incomplete", generation);
                IdentityArchive.AccountAnchor anchor = archive.findAccountAnchor(
                        observation.network, observation.mapping, observation.account);
                if (generation != IdentityArchive.generation() ||
                        !IdentityArchiveSettings.isEnabled(context)) return null;
                return encode(generation, node, anchor == null ? 0 : anchor.id, component.ids);
            }
        } catch (RuntimeException unavailable) {
            return status("incomplete", generation);
        }
    }

    /** Native mode is intentionally distinct from the sampled 6a wire format.
     * No partial component or account anchor can authorize a history transfer. */
    String resolve(Context context, String[] captured, String nick, long eventSeconds) {
        long generation = IdentityArchive.generation();
        long revision = IdentityArchive.moderationRevision();
        String missing = unavailable(generation, revision);
        long now = System.currentTimeMillis();
        if (!IdentityArchiveSettings.isEnabled(context) || captured == null ||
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
                        revision != IdentityArchive.moderationRevision() ||
                        !IdentityArchiveSettings.isEnabled(context)) return missing;
                long node = archive.findObservationNode(observation);
                // The passive writer coalesces for 200 ms. For a live, keyed
                // message only, ensure its exact observation exists before the
                // watchdog sees it. The same tuple is deduplicated by the archive.
                // No network requests and no writes on the IRC/UI callback.
                if (node == 0) {
                    if (!archive.recordRecognitionBatch(Collections.singletonList(
                            new IdentityRecognition.Event(observation)), generation)) return missing;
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
                        revision != IdentityArchive.moderationRevision() ||
                        !IdentityArchiveSettings.isEnabled(context)) return missing;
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
        if (wire == null || !IdentityArchiveSettings.isEnabled(context)) return false;
        return wire.startsWith("native|" + IdentityArchive.generation() + "|" +
                IdentityArchive.moderationRevision() + "|");
    }

    static boolean current(Context context, String wire) {
        if (!IdentityArchiveSettings.isEnabled(context) || wire == null) return false;
        int start = wire.indexOf('|');
        int end = wire.indexOf('|', start + 1);
        return start >= 0 && end > start &&
                Long.toString(IdentityArchive.generation()).equals(wire.substring(start + 1, end));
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
