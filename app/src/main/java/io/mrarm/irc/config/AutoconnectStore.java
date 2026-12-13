package io.mrarm.irc.config;

import android.util.AtomicFile;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Local automatic reconnection snapshot. Callers serialize reads and writes. */
public final class AutoconnectStore {
    private AutoconnectStore() {}

    public static final class Entry {
        public UUID uuid;
        public List<String> channels;

        public Entry(UUID uuid, List<String> channels) {
            this.uuid = uuid;
            this.channels = channels == null ? null : new ArrayList<>(channels);
        }
    }

    private static final class Snapshot {
        List<Entry> servers;
    }

    public static List<Entry> read(File file) throws IOException {
        if (!BackupManager.hasCommittedFile(file))
            return Collections.emptyList();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new AtomicFile(file).openRead(), StandardCharsets.UTF_8.newDecoder()))) {
            Snapshot snapshot = SettingsHelper.getGson().fromJson(reader, Snapshot.class);
            if (snapshot == null || snapshot.servers == null)
                throw new IOException("Invalid automatic reconnection snapshot");
            List<Entry> result = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            for (Entry entry : snapshot.servers) {
                if (entry == null || entry.uuid == null
                        || (entry.channels != null && entry.channels.contains(null)))
                    continue;
                if (seen.add(entry.uuid))
                    result.add(entry);
            }
            return result;
        } catch (RuntimeException error) {
            throw new IOException("Invalid automatic reconnection snapshot", error);
        }
    }

    public static void write(File file, List<Entry> entries) throws IOException {
        Snapshot snapshot = new Snapshot();
        snapshot.servers = entries;
        BackupManager.writeAtomic(file, SettingsHelper.getGson().toJson(snapshot)
                .getBytes(StandardCharsets.UTF_8));
    }
}
