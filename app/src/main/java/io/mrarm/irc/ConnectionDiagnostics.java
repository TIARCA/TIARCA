package io.mrarm.irc;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLPeerUnverifiedException;
import io.mrarm.chatlib.irc.NumericReplyException;

/** Classifies transport errors without exposing raw exception text or guessing at bans. */
final class ConnectionDiagnostics {
    enum Failure {
        CERTIFICATE_REJECTED(R.string.connection_event_certificate_rejected),
        CERTIFICATE(R.string.connection_event_certificate),
        DNS(R.string.connection_event_dns),
        BANNED(R.string.connection_event_banned),
        PASSWORD(R.string.connection_event_password),
        TIMEOUT(R.string.connection_event_timeout),
        REFUSED(R.string.connection_event_refused),
        UNREACHABLE(R.string.connection_event_unreachable),
        RESET(R.string.connection_event_reset),
        CLOSED(R.string.connection_event_closed),
        TLS(R.string.connection_event_tls),
        CONNECT_FAILED(R.string.connection_event_connect_failed),
        IO(R.string.connection_event_io),
        UNKNOWN(R.string.connection_event_unknown);

        final int messageRes;
        Failure(int messageRes) { this.messageRes = messageRes; }
    }

    static Failure classify(Throwable error) {
        Failure best = Failure.UNKNOWN;
        for (int depth = 0; error != null && depth < 16; depth++, error = error.getCause()) {
            Failure candidate = classifyOne(error);
            if (candidate.ordinal() < best.ordinal()) best = candidate;
        }
        return best;
    }

    private static Failure classifyOne(Throwable error) {
        if (error instanceof UserOverrideTrustManager.UserRejectedCertificateException)
            return Failure.CERTIFICATE_REJECTED;
        if (error instanceof CertificateException || error instanceof SSLPeerUnverifiedException
                || error instanceof java.security.cert.CertPathValidatorException)
            return Failure.CERTIFICATE;
        if (error instanceof UnknownHostException) return Failure.DNS;
        if (error instanceof NumericReplyException) {
            int code = ((NumericReplyException) error).getErrorCommandId();
            if (code == 465) return Failure.BANNED;
            if (code == 464) return Failure.PASSWORD;
        }
        if (error instanceof SocketTimeoutException) return Failure.TIMEOUT;
        if (error instanceof NoRouteToHostException) return Failure.UNREACHABLE;
        if (error instanceof EOFException) return Failure.CLOSED;
        if (error instanceof SocketException) {
            String message = error.getMessage() == null ? "" :
                    error.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("econnrefused") || message.contains("connection refused"))
                return Failure.REFUSED;
            if (message.contains("enetunreach") || message.contains("ehostunreach")
                    || message.contains("unreachable")) return Failure.UNREACHABLE;
            if (message.contains("etimedout") || message.contains("timed out"))
                return Failure.TIMEOUT;
            if (message.contains("econnreset") || message.contains("connection reset"))
                return Failure.RESET;
        }
        if (error instanceof SSLException) return Failure.TLS;
        if (error instanceof ConnectException) return Failure.CONNECT_FAILED;
        if (error instanceof IOException) return Failure.IO;
        return Failure.UNKNOWN;
    }

    private static final long REPEAT_INTERVAL_MS = 60_000L;
    private final Map<String, Long> lastShown = new HashMap<>();

    synchronized boolean shouldShow(String endpoint, String event, long elapsedMs) {
        String key = endpoint + "\n" + event;
        Long previous = lastShown.get(key);
        if (previous != null && elapsedMs - previous < REPEAT_INTERVAL_MS)
            return false;
        lastShown.put(key, elapsedMs);
        return true;
    }

    synchronized void clear() { lastShown.clear(); }
}
