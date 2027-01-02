package io.mrarm.irc.config;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ClientCertificateRestoreDiagnosticsTest {

    private static X509Certificate certificate;
    private static PrivateKey privateKey;
    private static byte[] privateKeyBytes;

    @BeforeClass
    public static void loadFixture() throws Exception {
        try (InputStream input = ClientCertificateRestoreDiagnosticsTest.class
                .getResourceAsStream("/tls/restore-test-cert.pem")) {
            certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(input);
        }
        String encodedKey = new String(Files.readAllBytes(Paths.get(
                ClientCertificateRestoreDiagnosticsTest.class.getResource(
                        "/tls/restore-test-key.pk8.b64").toURI())),
                java.nio.charset.StandardCharsets.US_ASCII).trim();
        privateKeyBytes = Base64.getDecoder().decode(encodedKey);
        privateKey = KeyFactory.getInstance("RSA").generatePrivate(
                new java.security.spec.PKCS8EncodedKeySpec(privateKeyBytes));
    }

    @Test
    public void sameInstallationWithValidProtectedKeyHasNoWarning() throws Exception {
        ServerConfigData server = protectedServer("Libera.Chat ORIG");
        assertTrue(inspect(Collections.singletonList(server), alias -> privateKey).isEmpty());
    }

    @Test
    public void newInstallationWithMissingProtectedKeyNamesOnlyThatServer() throws Exception {
        ServerConfigData server = protectedServer("SdS");
        assertProblem(Collections.singletonList(server), alias -> null,
                ClientCertificateRestoreDiagnostics.Problem.PROTECTED_KEY_MISSING);
    }

    @Test
    public void disabledStaleAliasIsIgnored() throws Exception {
        ServerConfigData server = protectedServer("Old network");
        server.presentClientCertificate = false;
        server.authMode = ServerConfigData.AUTH_SASL;
        assertTrue(inspect(Collections.singletonList(server), alias -> null).isEmpty());
    }

    @Test
    public void localProfileOutsideRestoreIsNeverInspected() throws Exception {
        ServerConfigData inBackup = protectedServer("Backup server");
        ServerConfigData unrelatedLocal = protectedServer("Local only");
        assertTrue(inspect(Collections.singletonList(inBackup), alias -> privateKey).isEmpty());
        assertProblem(Collections.singletonList(unrelatedLocal), alias -> null,
                ClientCertificateRestoreDiagnostics.Problem.PROTECTED_KEY_MISSING);
    }

    @Test
    public void importedPortableCertificateAndKeyAreAccepted() throws Exception {
        ServerConfigData server = new ServerConfigData();
        configureCertificate(server, "Portable server");
        server.authCertPrivKey = privateKeyBytes.clone();
        server.authCertPrivKeyType = "RSA";
        assertTrue(ClientCertificateRestoreDiagnostics.inspect(
                Collections.singletonList(server)).isEmpty());
    }

    @Test
    public void missingCertificateAndMismatchedKeyHaveDifferentCauses() throws Exception {
        ServerConfigData missing = new ServerConfigData();
        missing.name = "Missing certificate";
        missing.ssl = true;
        missing.presentClientCertificate = true;
        assertProblem(Collections.singletonList(missing), alias -> privateKey,
                ClientCertificateRestoreDiagnostics.Problem.CERTIFICATE_MISSING);

        ServerConfigData mismatch = protectedServer("Mismatched certificate");
        java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        PrivateKey wrongKey = generator.generateKeyPair().getPrivate();
        assertProblem(Collections.singletonList(mismatch), alias -> wrongKey,
                ClientCertificateRestoreDiagnostics.Problem.KEY_CERTIFICATE_MISMATCH);
    }

    @Test
    public void multipleRestoredProfilesKeepTheirOwnDiagnostic() throws Exception {
        ServerConfigData available = protectedServer("Available");
        ServerConfigData missing = protectedServer("Missing");
        List<ClientCertificateRestoreDiagnostics.Issue> issues = inspect(
                Arrays.asList(available, missing), alias ->
                        alias.endsWith("Missing") ? null : privateKey);
        assertEquals(1, issues.size());
        assertEquals("Missing", issues.get(0).serverName);
        assertEquals(ClientCertificateRestoreDiagnostics.Problem.PROTECTED_KEY_MISSING,
                issues.get(0).problem);
    }

    @Test
    public void repeatedInspectionDoesNotChangeCredentialFields() throws Exception {
        ServerConfigData server = protectedServer("Repeat");
        byte[] certBefore = server.authCertData.clone();
        String aliasBefore = server.authCertKeyStoreAlias;
        inspect(Collections.singletonList(server), alias -> privateKey);
        inspect(Collections.singletonList(server), alias -> privateKey);
        assertTrue(Arrays.equals(certBefore, server.authCertData));
        assertEquals(aliasBefore, server.authCertKeyStoreAlias);
        assertFalse(server.authCertPrivKey != null);
    }

    @Test
    public void selectiveAndFullRestoreInputsAreScopedIndependently() throws Exception {
        ServerConfigData selected = protectedServer("Selected");
        ServerConfigData omitted = protectedServer("Omitted");
        assertEquals(1, inspect(Collections.singletonList(selected), alias -> null).size());
        assertEquals(2, inspect(Arrays.asList(selected, omitted), alias -> null).size());
    }

    @Test
    public void keystoreFailureIsDifferentFromAnAbsentAlias() throws Exception {
        ServerConfigData server = protectedServer("Keystore error");
        assertProblem(Collections.singletonList(server), alias -> {
            throw new java.security.GeneralSecurityException("provider unavailable");
        }, ClientCertificateRestoreDiagnostics.Problem.KEYSTORE_UNAVAILABLE);
    }

    private static ServerConfigData protectedServer(String name) throws Exception {
        ServerConfigData server = new ServerConfigData();
        configureCertificate(server, name);
        server.authCertKeyStoreAlias = "io.tiarca.irc.client." + name.replace(' ', '-');
        return server;
    }

    private static void configureCertificate(ServerConfigData server, String name)
            throws Exception {
        server.name = name;
        server.uuid = UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        server.ssl = true;
        server.presentClientCertificate = true;
        server.authCertData = certificate.getEncoded();
    }

    private static List<ClientCertificateRestoreDiagnostics.Issue> inspect(
            List<ServerConfigData> servers,
            ClientCertificateRestoreDiagnostics.ProtectedKeyResolver resolver) {
        return ClientCertificateRestoreDiagnostics.inspect(servers, resolver);
    }

    private static void assertProblem(List<ServerConfigData> servers,
                                      ClientCertificateRestoreDiagnostics.ProtectedKeyResolver resolver,
                                      ClientCertificateRestoreDiagnostics.Problem expected) {
        List<ClientCertificateRestoreDiagnostics.Issue> issues = inspect(servers, resolver);
        assertEquals(1, issues.size());
        assertEquals(expected, issues.get(0).problem);
    }
}
