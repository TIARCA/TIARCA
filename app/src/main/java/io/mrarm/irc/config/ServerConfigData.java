package io.mrarm.irc.config;

import android.util.Log;

import java.io.ByteArrayInputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.regex.Pattern;

import io.mrarm.irc.R;
import io.mrarm.irc.util.DiagnosticLog;
import io.mrarm.irc.util.SimpleWildcardPattern;

public class ServerConfigData {

    private static final String AUTH_LEGACY_PASSWORD = "password";
    private static final String SIMOSNAP_DEPRECATED_ADDRESS = "irc.simosnap.org";
    private static final String SIMOSNAP_OFFICIAL_ADDRESS = "irc.simosnap.com";
    public static final String AUTH_SASL = "sasl";
    public static final String AUTH_SASL_EXTERNAL = "sasl_external";

    public String name;
    public UUID uuid;
    /** IRC logical network from ISUPPORT NETWORK or an explicit user/catalog association. */
    public String network;

    public String address;
    /** Ordered fallback addresses. The legacy address field remains the primary entry. */
    public List<String> addresses;
    public int port;
    public boolean ssl;
    public String charset;
    public String pass;
    public String authMode;
    public String authUser;
    public String authPass;
    public byte[] authCertData;
    public byte[] authCertPrivKey;
    public String authCertPrivKeyType;
    /** Non-exportable private key alias. Null for imported and legacy PKCS#8 identities. */
    public String authCertKeyStoreAlias;
    /** Null in pre-B2 configs: SASL EXTERNAL previously implied presenting a TLS certificate. */
    public Boolean presentClientCertificate;

    public List<String> nicks;
    public String user;
    public String realname;

    public List<String> autojoinChannels;
    public boolean rejoinChannels = true;
    /** Per-server preference. Null only while migrating configurations from older versions. */
    public Boolean hideJoinPartMessages;
    public List<String> execCommandsConnected;

    public List<IgnoreEntry> ignoreList;
    public List<MonitoredUser> monitoredUsers;

    public long storageLimit;

    public void migrateLegacyProperties() {
        migrateLegacyProperties(true);
    }

    public void migrateLegacyProperties(boolean legacyHideJoinPartMessages) {
        if (authMode != null && authMode.equals(AUTH_LEGACY_PASSWORD)) {
            pass = authPass;
            authPass = null;
            authMode = null;
        }
        if (address != null && SIMOSNAP_DEPRECATED_ADDRESS.equalsIgnoreCase(address.trim())) {
            address = SIMOSNAP_OFFICIAL_ADDRESS;
        }
        if (addresses != null) {
            for (int i = 0; i < addresses.size(); i++) {
                if (addresses.get(i) != null &&
                        SIMOSNAP_DEPRECATED_ADDRESS.equalsIgnoreCase(addresses.get(i).trim())) {
                    addresses.set(i, SIMOSNAP_OFFICIAL_ADDRESS);
                }
            }
        }
        if (addresses == null)
            addresses = new ArrayList<>();
        if (address != null && !address.trim().isEmpty() && !addresses.contains(address))
            addresses.add(addresses.isEmpty() ? 0 : addresses.size(), address);
        if (!addresses.isEmpty())
            address = addresses.get(0);
        if (hideJoinPartMessages == null)
            hideJoinPartMessages = legacyHideJoinPartMessages;
    }

    public boolean shouldHideJoinPartMessages() {
        return hideJoinPartMessages == null || hideJoinPartMessages;
    }

    public List<String> getConnectionAddresses() {
        ArrayList<String> result = new ArrayList<>();
        if (addresses != null) {
            for (String value : addresses) {
                String normalized = normalizeConnectionAddress(value);
                if (normalized != null && !normalized.isEmpty() && !result.contains(normalized))
                    result.add(normalized);
            }
        }
        String primary = normalizeConnectionAddress(address);
        if (primary != null && !primary.isEmpty() && !result.contains(primary))
            result.add(0, primary);
        return result;
    }

    public void setConnectionAddresses(List<String> values) {
        ArrayList<String> normalized = new ArrayList<>();
        if (values != null) {
            for (String value : values) {
                String canonical = normalizeConnectionAddress(value);
                if (canonical != null && !canonical.isEmpty() && !normalized.contains(canonical))
                    normalized.add(canonical);
            }
        }
        // Do not call getConnectionAddresses() here: it also reads the legacy primary field and
        // would silently prepend the old address after the user has replaced or reordered it.
        addresses = normalized;
        address = normalized.isEmpty() ? null : normalized.get(0);
    }

    private static String normalizeConnectionAddress(String value) {
        if (value == null)
            return null;
        String trimmed = value.trim();
        if (SIMOSNAP_DEPRECATED_ADDRESS.equalsIgnoreCase(trimmed))
            return SIMOSNAP_OFFICIAL_ADDRESS;
        return trimmed;
    }

    public boolean shouldPresentClientCertificate() {
        return AUTH_SASL_EXTERNAL.equals(authMode) || Boolean.TRUE.equals(presentClientCertificate);
    }

    public X509Certificate getAuthCert() {
        if (authCertData == null)
            return null;
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            return (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(authCertData));
        } catch (CertificateException e) {
            Log.e("ServerConfigData", "Failed to load cert data");
            e.printStackTrace();
            DiagnosticLog.e("TLS", () -> diagnosticId() +
                    " client certificate decode failed bytes=" + authCertData.length, e);
        }
        return null;
    }

    public PrivateKey getAuthPrivateKey() {
        try {
            if (authCertKeyStoreAlias != null)
                return ClientCertificateManager.getPrivateKey(authCertKeyStoreAlias);
            if (authCertPrivKey == null || authCertPrivKeyType == null)
                return null;
            KeyFactory factory = KeyFactory.getInstance(authCertPrivKeyType);
            PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(authCertPrivKey);
            return factory.generatePrivate(keySpec);
        } catch (GeneralSecurityException e) {
            Log.w("ServerConfigData", "Failed to load private key");
            e.printStackTrace();
            DiagnosticLog.e("TLS", () -> diagnosticId() +
                    " client private key decode failed algorithm=" +
                    (authCertKeyStoreAlias != null ? "AndroidKeyStore" :
                            (authCertPrivKeyType == null ? "unknown" : authCertPrivKeyType)) +
                    ", bytes=" + (authCertPrivKey == null ? 0 : authCertPrivKey.length), e);
        }
        return null;
    }

    private String diagnosticId() {
        return DiagnosticLog.pseudonym("server-config", uuid == null ? "unknown" : uuid.toString());
    }

    public static class IgnoreEntry {

        public String nick;
        public String user;
        public String host;
        public String comment;
        /** Absolute expiry time in milliseconds, or 0 for a permanent entry. */
        public long expiresAt;
        public transient Pattern nickRegex;
        public transient Pattern userRegex;
        public transient Pattern hostRegex;

        public boolean matchDirectMessages = true;
        public boolean matchDirectNotices = true;
        public boolean matchChannelMessages = true;
        public boolean matchChannelNotices = true;

        public boolean isExpired(long now) {
            return expiresAt > 0 && expiresAt <= now;
        }

        public void updateRegexes() {
            nickRegex = SimpleWildcardPattern.compile(nick);
            userRegex = SimpleWildcardPattern.compile(user);
            hostRegex = SimpleWildcardPattern.compile(host);
        }

    }

    /** Persisted per-network MONITOR configuration; presence itself is connection runtime state. */
    public static class MonitoredUser {
        public static final String STATE_UNKNOWN = "unknown";
        public static final String STATE_ONLINE = "online";
        public static final String STATE_OFFLINE = "offline";

        /** Stable display nickname. Kept for compatibility with pre-alias configurations. */
        public String nick;
        /** Last nickname reached by an observed NICK chain. Kept for backup compatibility. */
        public String currentNick;
        /** Persisted nicknames belonging to this client-side monitored group. */
        public List<MonitoredAlias> aliases;
        /** Aggregate compatibility field; reconstructed from aliases for every connection. */
        public transient boolean online;
        public boolean notifyOnline;
        public boolean notifyOffline;

        public String lastKnownState;
        public String lastKnownNick;
        public Long onlineSince;
        public Long lastSeen;
        public long lastStateTimestamp;
    }

    public static class MonitoredAlias {
        public static final String ORIGIN_MANUAL = "manual";
        public static final String ORIGIN_OBSERVED_NICK_CHANGE = "observed_nick_change";

        public String nick;
        public String origin;
        /** Presence is reconstructed from MONITOR and is never persisted. */
        public transient boolean online;
    }

}
