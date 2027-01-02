package io.mrarm.irc.config;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ServerConfigDataTest {
    @Test public void logicalNetworkSurvivesServerConfigurationSerialization() {
        ServerConfigData data=new ServerConfigData();
        data.name="IRCnet endpoint";data.network="IRCnet";data.address="one.example";
        ServerConfigData restored=new com.google.gson.Gson().fromJson(
                new com.google.gson.Gson().toJson(data),ServerConfigData.class);
        assertEquals("IRCnet",restored.network);
        assertEquals(data.uuid,restored.uuid);
        assertEquals(data.address,restored.address);
    }
    @Test public void migratesLegacyAddress() {
        ServerConfigData data = new ServerConfigData();
        data.address = "irc.example.net";
        data.migrateLegacyProperties();
        assertEquals(Arrays.asList("irc.example.net"), data.getConnectionAddresses());
    }

    @Test public void migratesDeprecatedSimosnapHostname() {
        ServerConfigData data = new ServerConfigData();
        data.address = "irc.simosnap.org";
        data.addresses = Arrays.asList("irc.simosnap.org", "fallback.simosnap.com");
        data.migrateLegacyProperties();
        assertEquals("irc.simosnap.com", data.address);
        assertEquals(Arrays.asList("irc.simosnap.com", "fallback.simosnap.com"),
                data.getConnectionAddresses());
    }

    @Test public void canonicalizesDeprecatedSimosnapHostnameWithoutMigration() {
        ServerConfigData data = new ServerConfigData();
        data.address = "irc.simosnap.org";
        assertEquals(Arrays.asList("irc.simosnap.com"), data.getConnectionAddresses());

        data.setConnectionAddresses(Arrays.asList("irc.simosnap.org"));
        assertEquals("irc.simosnap.com", data.address);
        assertEquals(Arrays.asList("irc.simosnap.com"), data.getConnectionAddresses());
    }

    @Test public void keepsOrderedUniqueFallbacks() {
        ServerConfigData data = new ServerConfigData();
        data.setConnectionAddresses(Arrays.asList("one.example", "two.example", "one.example"));
        assertEquals(Arrays.asList("one.example", "two.example"), data.getConnectionAddresses());
        assertEquals("one.example", data.address);
    }

    @Test public void replacingAddressesDoesNotRestoreOldPrimary() {
        ServerConfigData data = new ServerConfigData();
        data.address = "old.example";
        data.addresses = Arrays.asList("old.example", "fallback.example");

        data.setConnectionAddresses(Arrays.asList(" new-primary.example ",
                "new-fallback.example", "new-primary.example"));

        assertEquals(Arrays.asList("new-primary.example", "new-fallback.example"),
                data.getConnectionAddresses());
        assertEquals("new-primary.example", data.address);
    }

    @Test public void migratesLegacyJoinPartPreferencePerServer() {
        ServerConfigData hidden = new ServerConfigData();
        hidden.migrateLegacyProperties(true);
        assertTrue(hidden.shouldHideJoinPartMessages());

        ServerConfigData visible = new ServerConfigData();
        visible.migrateLegacyProperties(false);
        assertFalse(visible.shouldHideJoinPartMessages());

        visible.migrateLegacyProperties(true);
        assertFalse("A migrated per-server choice must not be overwritten",
                visible.shouldHideJoinPartMessages());
    }
}
