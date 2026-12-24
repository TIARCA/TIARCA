package io.mrarm.irc.util.theme;

import android.app.Application;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.irc.config.ChatBackgroundSettings;
import io.mrarm.irc.util.DefaultPreferences;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.ZipParameters;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class ThemeBackupRecoveryTest {
    private static File archive(Context context, UUID id, boolean image) throws Exception {
        File file = File.createTempFile("theme-recovery-", ".zip", context.getCacheDir());
        try (ZipFile zip = new ZipFile(file)) {
            ZipParameters params = new ZipParameters();
            params.setFileNameInZip("themes/theme-" + id + ".json");
            zip.addStream(new ByteArrayInputStream(
                    "{\"name\":\"Recovered\",\"base\":\"default\"}".getBytes(StandardCharsets.UTF_8)), params);
            if (image) {
                params.setFileNameInZip("interface/chat-background");
                zip.addStream(new ByteArrayInputStream(new byte[]{4,5,6}), params);
            }
        }
        return file;
    }

    @Test public void recoveryCompletesBackgroundAndRegistryAfterBothPresetRenames() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        UUID incoming = UUID.randomUUID(), old = UUID.randomUUID();
        File current = new File(context.getFilesDir(), "themes");
        assertTrue(current.mkdirs() || current.isDirectory());
        File oldFile = new File(current, "theme-" + old + ".json");
        Files.write(oldFile.toPath(), new byte[]{1});
        ChatBackgroundSettings.storeImage(context, new ByteArrayInputStream(new byte[]{1,2,3}));
        UserPresetStore.replaceMarkedPresetIds(context, Collections.singleton(old.toString()));
        File archive = archive(context, incoming, true);
        try (ZipFile zip = new ZipFile(archive); ThemeBackup prepared = ThemeBackup.prepare(context, zip)) {
            prepared.publishPending(Collections.singleton(incoming.toString()));
            File pending = new File(context.getNoBackupFilesDir(), "themes-restore-pending");
            File previous = new File(context.getFilesDir(), "themes-restore-previous");
            Files.move(current.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE);
            Files.move(new File(pending, "themes").toPath(), current.toPath(), StandardCopyOption.ATOMIC_MOVE);
            assertTrue(new File(previous, oldFile.getName()).isFile());
            assertArrayEquals(new byte[]{1,2,3}, Files.readAllBytes(ChatBackgroundSettings.getImageFile(context).toPath()));
            assertEquals(Collections.singleton(old.toString()), UserPresetStore.snapshotMarkedPresetIds(context));

            ThemeBackup.recoverPending(context, current);
            assertFalse(previous.exists());
            assertFalse(pending.exists());
            assertTrue(new File(current, "theme-" + incoming + ".json").isFile());
            assertArrayEquals(new byte[]{4,5,6}, Files.readAllBytes(ChatBackgroundSettings.getImageFile(context).toPath()));
            assertEquals(ChatBackgroundSettings.TYPE_IMAGE, ChatBackgroundSettings.getType(context));
            assertEquals(Collections.singleton(incoming.toString()), UserPresetStore.snapshotMarkedPresetIds(context));
            ThemeBackup.recoverPending(context, current);
            assertEquals(Collections.singleton(incoming.toString()), UserPresetStore.snapshotMarkedPresetIds(context));
        } finally { archive.delete(); }
    }

    @Test public void failedBackgroundReplacementRetainsPreviousPresetsForRetry() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        UUID incoming = UUID.randomUUID(), old = UUID.randomUUID();
        File current = new File(context.getFilesDir(), "themes");
        assertTrue(current.mkdirs() || current.isDirectory());
        File oldFile = new File(current, "theme-" + old + ".json");
        Files.write(oldFile.toPath(), new byte[]{1});
        UserPresetStore.replaceMarkedPresetIds(context, Collections.singleton(old.toString()));
        File active = ChatBackgroundSettings.getImageFile(context);
        assertTrue(active.getParentFile().mkdirs() || active.getParentFile().isDirectory());
        assertTrue(active.mkdir());
        File blocker = new File(active, "keep");
        assertTrue(blocker.createNewFile());
        File archive = archive(context, incoming, true);
        try (ZipFile zip = new ZipFile(archive); ThemeBackup prepared = ThemeBackup.prepare(context, zip)) {
            prepared.publishPending(Collections.singleton(incoming.toString()));
            try {
                ThemeBackup.recoverPending(context, current);
                fail("Expected background replacement failure");
            } catch (IOException expected) {}
            File previous = new File(context.getFilesDir(), "themes-restore-previous");
            assertTrue(new File(previous, oldFile.getName()).isFile());
            assertEquals(Collections.singleton(old.toString()), UserPresetStore.snapshotMarkedPresetIds(context));
            assertTrue(new File(context.getNoBackupFilesDir(), "themes-restore-pending").isDirectory());
            assertTrue(blocker.delete());
            assertTrue(active.delete());
            ThemeBackup.recoverPending(context, current);
            assertFalse(previous.exists());
            assertArrayEquals(new byte[]{4,5,6}, Files.readAllBytes(active.toPath()));
            assertEquals(Collections.singleton(incoming.toString()), UserPresetStore.snapshotMarkedPresetIds(context));
        } finally {
            blocker.delete();
            archive.delete();
        }
    }

    @Test public void noImageRecoveryCommitsColorAndClearsObsoleteBackground() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        UUID id = UUID.randomUUID();
        ChatBackgroundSettings.storeImage(context, new ByteArrayInputStream(new byte[]{1,2,3}));
        File archive = archive(context, id, false);
        try (ZipFile zip = new ZipFile(archive); ThemeBackup prepared = ThemeBackup.prepare(context, zip)) {
            prepared.publishPending(Collections.singleton(id.toString()));
            ThemeBackup.recoverPending(context, new File(context.getFilesDir(), "themes"));
            assertEquals(ChatBackgroundSettings.TYPE_COLOR, ChatBackgroundSettings.getType(context));
            assertFalse(ChatBackgroundSettings.getImageFile(context).exists());
            assertEquals(Collections.singleton(id.toString()), UserPresetStore.snapshotMarkedPresetIds(context));
        } finally { archive.delete(); }
    }

    @Test public void stagesMultiplePresetsAndTheirOwnAssets() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        File file = File.createTempFile("multiple-presets-", ".zip", context.getCacheDir());
        try {
            try (ZipFile zip = new ZipFile(file)) {
                ZipParameters params = new ZipParameters();
                String metadata = "{\"name\":\"Preset\",\"base\":\"default\",\"formatVersion\":"
                        + ThemeArchive.FORMAT_VERSION + ",\"assets\":{\""
                        + ThemeInfo.ASSET_CHAT_BACKGROUND + "\":\"assets/background\"}}";
                for (UUID id : java.util.Arrays.asList(first, second)) {
                    // Deliberately put the asset before its metadata.
                    params.setFileNameInZip("themes/assets/" + id + "/background");
                    zip.addStream(new ByteArrayInputStream(new byte[]{(byte) (id.equals(first) ? 1 : 2)}), params);
                    params.setFileNameInZip("themes/theme-" + id + ".json");
                    zip.addStream(new ByteArrayInputStream(metadata.getBytes(StandardCharsets.UTF_8)), params);
                }
            }
            try (ZipFile zip = new ZipFile(file); ThemeBackup prepared = ThemeBackup.prepare(context, zip)) {
                prepared.publishPending(new java.util.HashSet<>(java.util.Arrays.asList(first.toString(), second.toString())));
                File current = new File(context.getFilesDir(), "themes");
                ThemeBackup.recoverPending(context, current);
                assertTrue(new File(current, "theme-" + first + ".json").isFile());
                assertTrue(new File(current, "theme-" + second + ".json").isFile());
                assertArrayEquals(new byte[]{1}, Files.readAllBytes(new File(current, "assets/" + first + "/background").toPath()));
                assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(current, "assets/" + second + "/background").toPath()));
            }
        } finally { file.delete(); }
    }
}
