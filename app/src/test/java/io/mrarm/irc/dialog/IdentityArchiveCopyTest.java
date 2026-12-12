package io.mrarm.irc.dialog;

import org.junit.Test;
import static org.junit.Assert.*;

public class IdentityArchiveCopyTest {
    @Test public void maskPreservesRawComponentsAndCase() {
        assertEquals("MiXed!~ident@Cloak.A.B.IP",
                IdentityArchiveBrowser.fullMask("MiXed","~ident","Cloak.A.B.IP"));
    }
    @Test public void incompleteMaskCannotBeCopiedAsInventedValue() {
        assertNull(IdentityArchiveBrowser.fullMask("nick","","host"));
        assertNull(IdentityArchiveBrowser.fullMask("nick","ident",null));
        assertNull(IdentityArchiveBrowser.fullMask(null,"ident","host"));
        assertFalse(IdentityArchiveBrowser.hasValue(""));
        assertFalse(IdentityArchiveBrowser.hasValue(null));
    }
}
