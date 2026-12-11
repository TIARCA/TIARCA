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
    static final int CAPTURE_FIELDS = 8;
    private static final long SAMPLE_INTERVAL_MS = 2000;
    private static final int LIMIT = 64;
    private long nextSample;

    static String[] capture(Context context, String[] sender, String network,
                            IRCCaseMapping mapping) {
        if (!IdentityArchiveSettings.isEnabled(context) || network == null ||
                network.isEmpty() || mapping == null || sender.length != 5) return sender;
        String[] result = Arrays.copyOf(sender, CAPTURE_FIELDS);
        result[5] = network;
        result[6] = mapping.name();
        result[7] = Long.toString(IdentityArchive.generation());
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
                    captured[0], captured[1], captured[3], now);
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
