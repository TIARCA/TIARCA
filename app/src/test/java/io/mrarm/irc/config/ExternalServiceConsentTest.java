package io.mrarm.irc.config;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExternalServiceConsentTest {
    @Test public void fdroidRequiresIndividualExplicitConsentAndSupportsRevocation() {
        assertFalse(ExternalServiceConsent.isAllowed(true, false));
        assertTrue(ExternalServiceConsent.isAllowed(true, true));
        assertFalse(ExternalServiceConsent.isAllowed(true, false));
    }

    @Test public void standardBuildBehaviorRemainsUnchanged() {
        assertTrue(ExternalServiceConsent.isAllowed(false, false));
    }
}
