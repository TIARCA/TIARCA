package io.mrarm.irc;

import org.junit.Test;
import java.util.Arrays;
import io.mrarm.chatlib.android.storage.PrivateHistoryScope;
import static org.junit.Assert.*;

public class PrivateOpenIdentityTest {
    @Test public void acceptsOnlyMutuallyAuthorizedStableOwners() {
        PrivateHistoryScope a=new PrivateHistoryScope("archive/node/1",Arrays.asList("archive/node/2"));
        PrivateHistoryScope b=new PrivateHistoryScope("archive/node/2",Arrays.asList("archive/node/1"));
        assertTrue(PrivateOpenIdentity.same(a,b));
        assertTrue(PrivateOpenIdentity.same(a,a));
        assertFalse(PrivateOpenIdentity.same(a,new PrivateHistoryScope("archive/node/2")));
        assertFalse(PrivateOpenIdentity.same(a,new PrivateHistoryScope("archive/node/3")));
        assertFalse(PrivateOpenIdentity.same(a,new PrivateHistoryScope("session/123",Arrays.asList("archive/node/1"))));
        assertFalse(PrivateOpenIdentity.same(a,null));
    }
}
