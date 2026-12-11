package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class LuaArchiveIdentityTest {
    @Test public void metadataKeepsNodeAndAccountNamespacesSeparate() {
        assertEquals("ok|3|9|7|2,9,10", LuaArchiveIdentity.encode(3,9,7,
                Arrays.asList(10L,9L,2L)));
    }
    @Test public void incompleteOrOversizeNeverLooksAuthoritative() {
        assertEquals("incomplete|3|0|0|", LuaArchiveIdentity.encode(3,9,0,
                Collections.singletonList(2L)));
        assertEquals("incomplete|3|0|0|", LuaArchiveIdentity.encode(3,9,0,
                Collections.nCopies(65,9L)));
    }
}
