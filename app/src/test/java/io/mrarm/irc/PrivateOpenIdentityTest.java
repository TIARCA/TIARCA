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

    @Test public void accountAndIdentityOwnersNeedMutualArchiveAuthorization() {
        PrivateHistoryScope account=new PrivateHistoryScope("archive/account/7",
                Arrays.asList("archive/identity/19"));
        PrivateHistoryScope identity=new PrivateHistoryScope("archive/identity/19",
                Arrays.asList("archive/account/7"));
        assertTrue(PrivateOpenIdentity.same(account,identity));

        // Matching a visible nickname or an account label alone is not proof
        // that two private histories belong to the same IRC identity.
        assertFalse(PrivateOpenIdentity.same(new PrivateHistoryScope("archive/account/7"),
                new PrivateHistoryScope("archive/identity/19")));
        assertFalse(PrivateOpenIdentity.same(new PrivateHistoryScope("archive/identity/20"),
                identity));
    }

    @Test public void onlineCandidateRequiresTheSameFreshSessionAndOwner() {
        PrivateHistoryScope target=new PrivateHistoryScope("archive/node/8",
                Arrays.asList("archive/node/9"));
        PrivateHistoryScope candidate=new PrivateHistoryScope("archive/node/9",
                Arrays.asList("archive/node/8"));
        Object observedSession=new Object();
        assertTrue(PrivateOpenIdentity.sameVerifiedLivePeer(
                target,candidate,observedSession,observedSession));
        assertFalse(PrivateOpenIdentity.sameVerifiedLivePeer(
                target,candidate,observedSession,new Object()));
        assertFalse(PrivateOpenIdentity.sameVerifiedLivePeer(
                target,new PrivateHistoryScope("archive/node/10"),observedSession,observedSession));
        assertFalse(PrivateOpenIdentity.sameVerifiedLivePeer(
                target,candidate,null,null));
    }
}
