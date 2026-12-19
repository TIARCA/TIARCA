package io.mrarm.irc.setup;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackupDocumentCopyTest {
    @Test public void copiesLargeArchiveAndHandlesZeroLengthReadWithoutTruncation() throws Exception {
        byte[] data = new byte[49157];
        new java.util.Random(1).nextBytes(data);
        InputStream input = new ByteArrayInputStream(data) {
            boolean first = true;
            @Override public synchronized int read(byte[] b, int off, int len) {
                if (first) { first = false; return 0; }
                return super.read(b, off, len);
            }
        };
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertEquals(data.length, BackupProgressActivity.copyArchive(input, output));
        assertArrayEquals(data, output.toByteArray());
    }

    @Test public void writeFailureIsNotReportedAsSuccess() throws Exception {
        OutputStream failing = new OutputStream() {
            @Override public void write(int value) throws IOException {
                throw new IOException("injected");
            }
        };
        try {
            BackupProgressActivity.copyArchive(new ByteArrayInputStream(new byte[]{1}), failing);
            fail("Expected write failure");
        } catch (IOException expected) {
            assertEquals("injected", expected.getMessage());
        }
    }
}
