package io.mrarm.irc.util;

import android.app.Application;
import android.util.AtomicFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class FilePersistenceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void replacesAndVerifiesAcrossChunksIncludingEmptyFile() throws Exception {
        AtomicFile file = new AtomicFile(new File(folder.getRoot(), "data"));
        byte[] bytes = new byte[17001];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) i;
        FilePersistence.writeAtomic(file, bytes);
        assertArrayEquals(bytes, file.readFully());
        FilePersistence.writeAtomic(file, new byte[0]);
        assertArrayEquals(new byte[0], file.readFully());
    }

    @Test public void rejectsOversizeWithoutWritingPastLimit() throws Exception {
        byte[] bytes = new byte[17];
        Arrays.fill(bytes, (byte) 7);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            FilePersistence.copyLimited(new ByteArrayInputStream(bytes), output, 16, 8, "too large");
            fail("Expected size rejection");
        } catch (IOException expected) {
            assertEquals("too large", expected.getMessage());
        }
        assertEquals(16, output.size());
        assertArrayEquals(bytes, FilePersistence.readLimited(new ByteArrayInputStream(bytes), 17, 8, "too large"));
    }

    @Test public void failedStartDoesNotReportSuccess() throws Exception {
        File parent = folder.newFile();
        try {
            FilePersistence.writeAtomic(new AtomicFile(new File(parent, "data")), new byte[]{1});
            fail("Expected write failure");
        } catch (IOException expected) { }
    }
}
