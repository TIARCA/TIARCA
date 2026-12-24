package io.mrarm.irc.config;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AutoconnectStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void roundTripAndEmptyReplacement() throws Exception {
        File file = new File(folder.getRoot(), "connected_servers.json");
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        assertTrue(AutoconnectStore.read(file).isEmpty());
        AutoconnectStore.write(file, Arrays.asList(
                new AutoconnectStore.Entry(first, Arrays.asList("#caffè", "Nick")),
                new AutoconnectStore.Entry(second, null)));
        List<AutoconnectStore.Entry> entries = AutoconnectStore.read(file);
        assertEquals(2, entries.size());
        assertEquals(first, entries.get(0).uuid);
        assertEquals(Arrays.asList("#caffè", "Nick"), entries.get(0).channels);
        assertEquals(second, entries.get(1).uuid);
        assertNull(entries.get(1).channels);
        AutoconnectStore.write(file, Collections.emptyList());
        assertTrue(AutoconnectStore.read(file).isEmpty());
        assertTrue(file.isFile());
    }

    @Test public void recoversCommittedBackupAndIgnoresUncommittedNewFile() throws Exception {
        File file = new File(folder.getRoot(), "connected_servers.json");
        UUID id = UUID.randomUUID();
        AutoconnectStore.write(file, Collections.singletonList(
                new AutoconnectStore.Entry(id, Collections.emptyList())));
        File backup = new File(file.getPath() + ".bak");
        Files.move(file.toPath(), backup.toPath());
        Files.write(file.toPath(), "{".getBytes(StandardCharsets.UTF_8));
        assertEquals(id, AutoconnectStore.read(file).get(0).uuid);
        assertFalse(backup.exists());
        Files.delete(file.toPath());
        Files.write(new File(file.getPath() + ".new").toPath(), "{}".getBytes(StandardCharsets.UTF_8));
        assertTrue(AutoconnectStore.read(file).isEmpty());
    }

    @Test public void legacyEntriesAreDeduplicatedAndInvalidRowsIgnored() throws Exception {
        File file = new File(folder.getRoot(), "connected_servers.json");
        UUID id = UUID.randomUUID();
        String entry = "{\"uuid\":\"" + id + "\",\"channels\":[\"#room\"]}";
        String json = "{\"servers\":[null,{}, " + entry + "," + entry + "]}";
        Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        List<AutoconnectStore.Entry> entries = AutoconnectStore.read(file);
        assertEquals(1, entries.size());
        assertEquals(id, entries.get(0).uuid);
        assertEquals(Collections.singletonList("#room"), entries.get(0).channels);
        Files.write(file.toPath(), "{}".getBytes(StandardCharsets.UTF_8));
        try {
            AutoconnectStore.read(file);
            fail("Missing servers list accepted");
        } catch (IOException expected) {}
    }
}
