package io.mrarm.irc.config;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class LegacyLogMigrationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private File write(File root, String path, byte... bytes) throws IOException {
        File file = new File(root, path);
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), bytes);
        return file;
    }

    @Test public void copiesCompleteServerTreeAndRemovesSource() throws Exception {
        File source = temp.newFolder("internal");
        File target = temp.newFolder("external");
        write(source, "server/day.db", (byte) 1);
        write(source, "server/day.db-wal", (byte) 2);
        assertTrue(LegacyLogMigration.migrate(source, target));
        assertFalse(source.exists());
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(new File(target, "server/day.db").toPath()));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(target, "server/day.db-wal").toPath()));
    }

    @Test public void conflictPreservesEntireServerAndOtherServersMigrate() throws Exception {
        File source = temp.newFolder("internal");
        File target = temp.newFolder("external");
        File original = write(source, "server/day.db", (byte) 1);
        File wal = write(source, "server/day.db-wal", (byte) 2);
        File existing = write(target, "server/day.db", (byte) 3);
        write(source, "other/day.db", (byte) 4);
        assertFalse(LegacyLogMigration.migrate(source, target));
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(original.toPath()));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(wal.toPath()));
        assertArrayEquals(new byte[]{3}, Files.readAllBytes(existing.toPath()));
        assertFalse(new File(target, "server/day.db-wal").exists());
        assertFalse(new File(source, "other").exists());
        assertTrue(new File(target, "other/day.db").exists());
    }

    @Test public void identicalCopyAllowsInterruptedCleanupToResume() throws Exception {
        File source = temp.newFolder("internal");
        File target = temp.newFolder("external");
        write(source, "server/day.db", (byte) 7);
        write(target, "server/day.db", (byte) 7);
        write(target, "server/other.db", (byte) 8);
        assertTrue(LegacyLogMigration.migrate(source, target));
        assertFalse(source.exists());
        assertTrue(new File(target, "server/other.db").exists());
    }

    @Test public void failedDestinationCreationLeavesOriginal() throws Exception {
        File source = temp.newFolder("internal");
        File original = write(source, "server/day.db", (byte) 1);
        File target = temp.newFile("external");
        try {
            LegacyLogMigration.migrate(source, target);
            fail("Expected IOException");
        } catch (IOException expected) {
            assertArrayEquals(new byte[]{1}, Files.readAllBytes(original.toPath()));
            assertTrue(target.isFile());
        }
    }

    @Test public void sameDirectoryIsNeverDeleted() throws Exception {
        File source = temp.newFolder("internal");
        File original = write(source, "server/day.db", (byte) 1);
        assertTrue(LegacyLogMigration.migrate(source, source));
        assertTrue(original.isFile());
    }
}
