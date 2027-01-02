package io.mrarm.irc.config;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ServerCertificateManagerPersistenceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private X509Certificate certificate() throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/tls/self-signed-test-cert.pem")) {
            assertNotNull(input);
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
        }
    }

    @Test public void failedWriteDoesNotPublishCertificateException() throws Exception {
        File blocked = temp.newFile("blocked-parent");
        ServerCertificateManager manager = ServerCertificateManager.get(new File(blocked, "certs.jks"));
        X509Certificate cert = certificate();
        assertFalse(manager.hasCertificate(cert));
        manager.addCertificateException(cert);
        assertFalse(manager.hasCertificate(cert));
        assertNull(manager.getCertificate("missing"));
    }

    @Test public void failedRemovalKeepsCommittedExceptionUntilSuccessfulRetry() throws Exception {
        File file = new File(temp.getRoot(), "certs.jks");
        ServerCertificateManager manager = ServerCertificateManager.get(file);
        X509Certificate cert = certificate();
        manager.addCertificateException(cert);
        assertTrue(manager.hasCertificate(cert));
        String alias = manager.getCertificateAliases().get(0);
        File blocked = new File(file.getPath() + ".new");
        assertTrue(blocked.mkdir());
        File child = new File(blocked, "keep");
        assertTrue(child.createNewFile());
        try {
            manager.removeCertificate(alias);
            assertTrue(manager.hasCertificate(cert));
            assertEquals(cert, manager.getCertificate(alias));
        } finally {
            child.delete();
            blocked.delete();
        }
        manager.removeCertificate(alias);
        assertFalse(manager.hasCertificate(cert));
    }
}
