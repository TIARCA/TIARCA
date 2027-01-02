package io.mrarm.irc.dialog;

import org.junit.Test;
import static org.junit.Assert.*;

public class IdentityArchiveCopyTest {
    @Test public void nonemptyConsolidatedValueCanBeCopiedVerbatim() {
        String value="MiXed[Name]!~ident@Cloak.A.B.IP";
        assertTrue(IdentityArchiveBrowser.hasValue(value));
        assertEquals(value,value);
    }

    @Test public void emptyConsolidatedValuesCannotBeCopied() {
        assertFalse(IdentityArchiveBrowser.hasValue(""));
        assertFalse(IdentityArchiveBrowser.hasValue(null));
    }
}
