package io.mrarm.irc.config;

import java.io.ByteArrayInputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/** Local, read-only diagnostics for client credentials in the profiles restored from a backup. */
public final class ClientCertificateRestoreDiagnostics {

    public enum Problem {
        CERTIFICATE_MISSING,
        CERTIFICATE_INVALID,
        CERTIFICATE_EXPIRED,
        CERTIFICATE_NOT_YET_VALID,
        PRIVATE_KEY_MISSING,
        PROTECTED_KEY_MISSING,
        KEYSTORE_UNAVAILABLE,
        PRIVATE_KEY_INVALID,
        KEY_CERTIFICATE_MISMATCH,
        PRIVATE_KEY_UNUSABLE
    }

    public static final class Issue {
        public final String serverName;
        public final Problem problem;

        private Issue(String serverName, Problem problem) {
            this.serverName = serverName;
            this.problem = problem;
        }
    }

    interface ProtectedKeyResolver {
        PrivateKey resolve(String alias) throws GeneralSecurityException;
    }

    private ClientCertificateRestoreDiagnostics() {
    }

    public static List<Issue> inspect(Collection<ServerConfigData> restoredServers) {
        return inspect(restoredServers, ClientCertificateManager::getPrivateKey);
    }

    static List<Issue> inspect(Collection<ServerConfigData> restoredServers,
                               ProtectedKeyResolver protectedKeyResolver) {
        if (restoredServers == null || restoredServers.isEmpty())
            return Collections.emptyList();
        List<Issue> issues = new ArrayList<>();
        for (ServerConfigData server : restoredServers) {
            if (server == null || !server.ssl || !server.shouldPresentClientCertificate())
                continue;

            X509Certificate certificate;
            if (server.authCertData == null || server.authCertData.length == 0) {
                issues.add(issue(server, Problem.CERTIFICATE_MISSING));
                continue;
            }
            try {
                certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(server.authCertData));
            } catch (CertificateException | RuntimeException error) {
                issues.add(issue(server, Problem.CERTIFICATE_INVALID));
                continue;
            }
            try {
                certificate.checkValidity();
            } catch (CertificateExpiredException error) {
                issues.add(issue(server, Problem.CERTIFICATE_EXPIRED));
                continue;
            } catch (CertificateNotYetValidException error) {
                issues.add(issue(server, Problem.CERTIFICATE_NOT_YET_VALID));
                continue;
            }

            PrivateKey privateKey;
            if (server.authCertKeyStoreAlias != null) {
                try {
                    privateKey = protectedKeyResolver.resolve(server.authCertKeyStoreAlias);
                } catch (GeneralSecurityException | RuntimeException error) {
                    issues.add(issue(server, Problem.KEYSTORE_UNAVAILABLE));
                    continue;
                }
                if (privateKey == null) {
                    issues.add(issue(server, Problem.PROTECTED_KEY_MISSING));
                    continue;
                }
            } else {
                if (server.authCertPrivKey == null || server.authCertPrivKeyType == null) {
                    issues.add(issue(server, Problem.PRIVATE_KEY_MISSING));
                    continue;
                }
                try {
                    privateKey = KeyFactory.getInstance(server.authCertPrivKeyType)
                            .generatePrivate(new PKCS8EncodedKeySpec(server.authCertPrivKey));
                } catch (GeneralSecurityException | RuntimeException error) {
                    issues.add(issue(server, Problem.PRIVATE_KEY_INVALID));
                    continue;
                }
            }

            try {
                if (!ClientCertificateManager.keyMatchesCertificate(certificate, privateKey))
                    issues.add(issue(server, Problem.KEY_CERTIFICATE_MISMATCH));
            } catch (GeneralSecurityException | RuntimeException error) {
                issues.add(issue(server, Problem.PRIVATE_KEY_UNUSABLE));
            }
        }
        return issues;
    }

    private static Issue issue(ServerConfigData server, Problem problem) {
        String name = server.name;
        if (name == null || name.trim().isEmpty())
            name = server.address;
        if (name == null || name.trim().isEmpty())
            name = server.uuid == null ? "?" : server.uuid.toString();
        return new Issue(name.trim(), problem);
    }
}
