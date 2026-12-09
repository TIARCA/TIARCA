package io.mrarm.irc;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.Test;
import io.mrarm.chatlib.irc.NumericReplyException;
import static org.junit.Assert.*;
import static io.mrarm.irc.ConnectionDiagnostics.Failure.*;

public class ConnectionDiagnosticsTest {
    @Test public void classifySpecificFailuresWithoutInferringBan() {
        assertEquals(DNS, ConnectionDiagnostics.classify(new UnknownHostException()));
        assertEquals(REFUSED, ConnectionDiagnostics.classify(new ConnectException("ECONNREFUSED")));
        assertEquals(CONNECT_FAILED, ConnectionDiagnostics.classify(new ConnectException()));
        assertEquals(TIMEOUT, ConnectionDiagnostics.classify(new SocketTimeoutException()));
        assertEquals(UNREACHABLE, ConnectionDiagnostics.classify(new NoRouteToHostException()));
        assertEquals(RESET, ConnectionDiagnostics.classify(new SocketException("ECONNRESET")));
        assertEquals(CLOSED, ConnectionDiagnostics.classify(new EOFException()));
        assertEquals(TLS, ConnectionDiagnostics.classify(new SSLHandshakeException("handshake")));
        assertEquals(CERTIFICATE, ConnectionDiagnostics.classify(new SSLHandshakeException("handshake")
                .initCause(new CertificateException())));
        assertEquals(CERTIFICATE_REJECTED, ConnectionDiagnostics.classify(new IOException(
                new UserOverrideTrustManager.UserRejectedCertificateException())));
        assertEquals(BANNED, ConnectionDiagnostics.classify(new NumericReplyException(465, "banned")));
        assertEquals(PASSWORD, ConnectionDiagnostics.classify(new NumericReplyException(464, "password")));
        assertEquals(UNKNOWN, ConnectionDiagnostics.classify(new RuntimeException("blacklisted")));
    }

    @Test public void repeatLimitIsPerEndpointAndEventAndResetsAfterSuccess() {
        ConnectionDiagnostics diagnostics = new ConnectionDiagnostics();
        assertTrue(diagnostics.shouldShow("a:6697", "failure.DNS", 0));
        assertFalse(diagnostics.shouldShow("a:6697", "failure.DNS", 5000));
        assertTrue(diagnostics.shouldShow("b:6697", "failure.DNS", 5000));
        assertTrue(diagnostics.shouldShow("a:6697", "failure.TLS", 5000));
        assertFalse(diagnostics.shouldShow("a:6697", "failure.DNS", 59999));
        assertTrue(diagnostics.shouldShow("a:6697", "failure.DNS", 60000));
        diagnostics.clear();
        assertTrue(diagnostics.shouldShow("a:6697", "failure.DNS", 60001));
    }
}
