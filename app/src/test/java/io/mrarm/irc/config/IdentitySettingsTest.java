package io.mrarm.irc.config;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

public class IdentitySettingsTest {

    @Test
    public void automaticIdentityUsesTheExpectedIrcSafeFormat() {
        assertTrue(IdentitySettings.createAutomaticIdentity().matches("TIARCA\\d{4}"));
    }

    @Test
    public void nicknameConfigurationRequiresNonBlankNickname() {
        assertFalse(IdentitySettings.hasNickname(null));
        assertFalse(IdentitySettings.hasNickname(new String[] { "", "  " }));
        assertTrue(IdentitySettings.hasNickname(new String[] { "  nick  " }));
    }

    @Test
    public void newServerNicknamePrefersServerThenGlobalThenGenerated() {
        assertArrayEquals(new String[] { "serverNick", "globalNick" },
                IdentitySettings.resolveNewServerNicknames(
                        new String[] { "serverNick" }, new String[] { "globalNick" }));
        assertArrayEquals(new String[] { "globalNick" },
                IdentitySettings.resolveNewServerNicknames(
                        new String[] { "  " }, new String[] { "globalNick" }));
        assertArrayEquals(new String[] { "serverNick", "globalNick" },
                IdentitySettings.resolveNewServerNicknames(
                        new String[] { "globalNick", "serverNick" }, new String[] { "globalNick" }));
        assertArrayEquals(new String[] { "serverNick" },
                IdentitySettings.resolveNewServerNicknames(
                        new String[] { "serverNick" }, null));
        assertTrue(IdentitySettings.resolveNewServerNicknames(null, null)[0]
                .matches("TIARCA\\d{4}"));
    }
}
