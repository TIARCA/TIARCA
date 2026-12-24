package io.mrarm.irc.config;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.style.StyleSpan;
import android.util.Log;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.security.KeyStore;
import java.security.GeneralSecurityException;
import java.security.KeyStoreException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import io.mrarm.irc.util.ColoredTextBuilder;
import io.mrarm.irc.util.DiagnosticLog;

public class ServerCertificateManager {

    private static final String TAG = "CertificateManager";

    private static final Map<String, WeakReference<ServerCertificateManager>> mInstances = new HashMap<>();

    public static ServerCertificateManager get(File file) {
        if (file == null)
            return new ServerCertificateManager(null);
        synchronized (mInstances) {
            WeakReference<ServerCertificateManager> instance = mInstances.get(file.getAbsolutePath());
            if (instance != null) {
                ServerCertificateManager helper = instance.get();
                if (helper != null)
                    return helper;
            }
            ServerCertificateManager ret = new ServerCertificateManager(file);
            mInstances.put(file.getAbsolutePath(), new WeakReference<>(ret));
            return ret;
        }
    }

    public static ServerCertificateManager get(Context context, UUID serverUUID) {
        return get(ServerConfigManager.getInstance(context).getServerSSLCertsFile(serverUUID));
    }

    private File mKeyStoreFile;
    private KeyStore mKeyStore;
    private X509TrustManager mKeyStoreTrustManager;

    private ServerCertificateManager(File keyStoreFile) {
        mKeyStoreFile = keyStoreFile;
        if (keyStoreFile != null && BackupManager.hasCommittedFile(keyStoreFile)) {
            try {
                try (InputStream input = new AtomicFile(mKeyStoreFile).openRead()) { loadKeyStore(input); }
                DiagnosticLog.d("TLS", () -> "Certificate exception store loaded");
            } catch (Exception e) {
                Log.w(TAG, "Failed to load keystore");
                DiagnosticLog.e("TLS", () -> "Certificate exception store load failed", e);
                mKeyStore = null;
            }
        }
    }

    @Override
    protected void finalize() throws Throwable {
        synchronized (mInstances) {
            if (mKeyStoreFile != null) {
                String path = mKeyStoreFile.getAbsolutePath();
                if (mInstances.containsKey(path)) {
                    if (mInstances.get(path).get() == this)
                        mInstances.remove(path);
                }
            }
        }
        super.finalize();
    }

    public void loadKeyStore(InputStream stream) throws KeyStoreException, IOException,
            CertificateException, NoSuchAlgorithmException {
        synchronized (this) {
            KeyStore loaded = KeyStore.getInstance(KeyStore.getDefaultType());
            loaded.load(stream, null);
            mKeyStore = loaded;
            mKeyStoreTrustManager = null;
        }
    }

    private KeyStore copyKeyStore() throws GeneralSecurityException, IOException {
        KeyStore copy = KeyStore.getInstance(KeyStore.getDefaultType());
        if (mKeyStore == null) {
            copy.load(null, null);
        } else {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            mKeyStore.store(bytes, null);
            copy.load(new java.io.ByteArrayInputStream(bytes.toByteArray()), null);
        }
        return copy;
    }

    private void commitKeyStore(KeyStore replacement) throws GeneralSecurityException, IOException {
        if (mKeyStoreFile != null) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            replacement.store(output, null);
            BackupManager.writeAtomic(mKeyStoreFile, output.toByteArray());
        }
        mKeyStore = replacement;
        mKeyStoreTrustManager = null;
    }

    private void createKeyStoreIfNull() throws KeyStoreException, IOException, CertificateException,
            NoSuchAlgorithmException {
        synchronized (this) {
            if (mKeyStore == null) {
                mKeyStore = KeyStore.getInstance(KeyStore.getDefaultType());
                mKeyStore.load(null, null);
                DiagnosticLog.d("TLS", () -> "Created empty certificate exception store");
            }
        }
    }

    public void saveKeyStore(OutputStream stream) throws KeyStoreException, IOException,
            CertificateException, NoSuchAlgorithmException {
        synchronized (this) {
            createKeyStoreIfNull();
            mKeyStore.store(stream, null);
        }
    }

    public void saveKeyStore() throws KeyStoreException, IOException, CertificateException,
            NoSuchAlgorithmException {
        synchronized (this) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            saveKeyStore(output);
            BackupManager.writeAtomic(mKeyStoreFile, output.toByteArray());
            mKeyStoreTrustManager = null;
        }
        DiagnosticLog.d("TLS", () -> "Certificate exception store saved");
    }

    synchronized void restoreKeyStore(InputStream input) throws GeneralSecurityException, IOException {
        KeyStore replacement = KeyStore.getInstance(KeyStore.getDefaultType());
        replacement.load(input, null);
        commitKeyStore(replacement);
    }

    synchronized void resetForRestore() throws IOException {
        // Clear in-memory trust even if deletion fails; never retain an old
        // exception after a request to reset the store.
        mKeyStore = null;
        mKeyStoreTrustManager = null;
        if (mKeyStoreFile != null && !BackupManager.deleteAtomic(mKeyStoreFile))
            throw new IOException("Unable to remove previous certificate exception store");
    }

    public void addCertificateException(X509Certificate certificate) {
        synchronized (this) {
            try {
                KeyStore replacement = copyKeyStore();
                replacement.setCertificateEntry("cert-" + UUID.randomUUID(), certificate);
                commitKeyStore(replacement);
                DiagnosticLog.i("TLS", () -> "Certificate exception added");
            } catch (Exception e) {
                Log.e(TAG, "Failed to add certificate exception");
                e.printStackTrace();
                DiagnosticLog.e("TLS", () -> "Adding certificate exception failed", e);
            }
        }
    }

    public void removeCertificate(String alias) {
        synchronized (this) {
            if (mKeyStore == null)
                return;
            try {
                KeyStore replacement = copyKeyStore();
                replacement.deleteEntry(alias);
                commitKeyStore(replacement);
                DiagnosticLog.i("TLS", () -> "Certificate exception removed");
            } catch (Exception e) {
                Log.e(TAG, "Failed to remove certificate");
                e.printStackTrace();
                DiagnosticLog.e("TLS", () -> "Removing certificate exception failed", e);
            }
        }
    }

    public List<String> getCertificateAliases() {
        synchronized (this) {
            if (mKeyStore == null)
                return null;
            try {
                List<String> aliases = Collections.list(mKeyStore.aliases());
                final int count = aliases.size();
                DiagnosticLog.d("TLS", () -> "Certificate exception aliases loaded count=" + count);
                return aliases;
            } catch (KeyStoreException e) {
                DiagnosticLog.w("TLS", () -> "Reading certificate exception aliases failed", e);
                return null;
            }
        }
    }

    public X509Certificate getCertificate(String alias) {
        synchronized (this) {
            try {
                if (mKeyStore == null) return null;
                Certificate certificate = mKeyStore.getCertificate(alias);
                return certificate instanceof X509Certificate ? (X509Certificate) certificate : null;
            } catch (KeyStoreException e) {
                DiagnosticLog.w("TLS", () -> "Reading certificate exception failed", e);
                return null;
            }
        }
    }

    public boolean hasCertificate(Certificate certificate) throws KeyStoreException {
        synchronized (this) {
            return mKeyStore != null && mKeyStore.getCertificateAlias(certificate) != null;
        }
    }

    public void checkServerTrusted(X509Certificate[] chain, String authType)
            throws CertificateException {
        synchronized (this) {
            if (mKeyStoreTrustManager == null && mKeyStore != null)
                mKeyStoreTrustManager = createKeyStoreTrustManager(mKeyStore);
            if (mKeyStoreTrustManager == null) {
                DiagnosticLog.w("TLS", () ->
                        "Certificate exception trust check unavailable: key store is empty", null);
                throw new CertificateException("Key store is null");
            }
            final int chainLength = chain == null ? 0 : chain.length;
            DiagnosticLog.d("TLS", () ->
                    "Checking server certificate against exception store chainLength=" +
                            chainLength + ", authType=" + authType);
            mKeyStoreTrustManager.checkServerTrusted(chain, authType);
        }
    }

    public static SpannableString buildCertOverviewString(X509Certificate cert) {
        String sha1Fingerprint;
        try {
            StringBuilder builder = new StringBuilder();
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(cert.getEncoded());
            for (byte b : bytes)
                builder.append(String.format("%02x ", b));
            sha1Fingerprint = builder.toString();
        } catch (NoSuchAlgorithmException | CertificateEncodingException e) {
            throw new RuntimeException(e);
        }

        ColoredTextBuilder builder = new ColoredTextBuilder();
        builder.append("Subject: ", new StyleSpan(Typeface.BOLD));
        builder.append(cert.getSubjectX500Principal().getName().replace(",", ",\u200B"));
        builder.append("\nApplies to: ", new StyleSpan(Typeface.BOLD));
        builder.append(buildCertAppliesToString(cert));
        builder.append("\nIssuer: ", new StyleSpan(Typeface.BOLD));
        builder.append(cert.getIssuerDN().toString().replace(",", ",\u200B"));
        builder.append("\nSHA1 fingerprint:\n", new StyleSpan(Typeface.BOLD));
        builder.append(sha1Fingerprint);
        return SpannableString.valueOf(builder.getSpannable());
    }

    public static String buildCertAppliesToString(X509Certificate cert) {
        List<String> elements = new ArrayList<>();
        try {
            Collection<List<?>> altNames = cert.getSubjectAlternativeNames();
            if (altNames != null) {
                for (List<?> altName : altNames) {
                    Integer altNameType = (Integer) altName.get(0);
                    if (altNameType != 2 && altNameType != 7) // dns or ip
                        continue;
                    elements.add((String) altName.get(1));
                }
            }
        } catch (CertificateParsingException ignored) {
            DiagnosticLog.w("TLS", () -> "Certificate subjectAltName parsing failed", ignored);
        }

        if (elements.size() == 0)
            return "none";
        return TextUtils.join(",", elements.toArray());
    }

    public static X509TrustManager createKeyStoreTrustManager(KeyStore keyStore) {
        try {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            factory.init(keyStore);
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509TrustManager)
                    return (X509TrustManager) manager;
            }
        } catch (NoSuchAlgorithmException | KeyStoreException e) {
            DiagnosticLog.e("TLS", () -> "Creating certificate exception trust manager failed", e);
            throw new RuntimeException(e);
        }
        DiagnosticLog.w("TLS", () -> "No X509 trust manager available for exception store", null);
        return null;
    }

}
