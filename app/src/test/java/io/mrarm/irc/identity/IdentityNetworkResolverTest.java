package io.mrarm.irc.identity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Locale;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityNetworkResolverTest {
    @Test public void networkIsCaseInsensitiveAndLocaleIndependent() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals(IdentityRecognition.network("EFNet"),
                    IdentityRecognition.network("efnet"));
            assertEquals(IdentityRecognition.network("IRCnet"),
                    IdentityRecognition.network("IRCNET"));
            assertNotEquals(IdentityRecognition.network("IRCnet"),
                    IdentityRecognition.network("EFnet"));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test public void resolvesInRequiredOrderAndRefusesSilentConflict() {
        IdentityNetworkResolver.Result result = IdentityNetworkResolver.resolve(
                "IRCnet", "ircnet", "other");
        assertEquals(IdentityNetworkResolver.Source.SERVER, result.source);
        assertEquals(IdentityNetworkResolver.namespace("IRCnet"), result.namespace);

        assertEquals(IdentityNetworkResolver.Source.PERSISTED,
                IdentityNetworkResolver.resolve(null, "OFTC", "other").source);
        assertEquals(IdentityNetworkResolver.namespace("OFTC"),
                IdentityNetworkResolver.resolve(null, "OFTC", "other").namespace);

        assertEquals(IdentityNetworkResolver.Source.CATALOG,
                IdentityNetworkResolver.resolve(null, null, "Libera.Chat").source);
        assertEquals(IdentityNetworkResolver.Source.MANUAL,
                IdentityNetworkResolver.resolve(null, null, null).source);

        result = IdentityNetworkResolver.resolve("EFnet", "IRCnet", null);
        assertTrue(result.conflict());
        assertFalse(result.resolved());
    }

    @Test public void preservesSimosnapLogicalNamespaceWithoutEndpointInput() {
        assertEquals(IdentityRecognition.SIMOSNAP,
                IdentityNetworkResolver.namespace("SimosNap"));
    }

    @Test public void existingCatalogValuesRemainExactAndUnknownProfilesDoNotGuess() {
        android.content.Context context=androidx.test.core.app.ApplicationProvider.getApplicationContext();
        java.util.Map<String,String> expected=new java.util.LinkedHashMap<>();
        expected.put("EFnet","EFnet"); expected.put("EsperNet","EsperNet");
        expected.put("Freenode","freenode"); expected.put("GameSurge","GameSurge");
        expected.put("IRCnet","IRCnet"); expected.put("Libera.Chat","Libera.Chat");
        expected.put("OFTC","OFTC"); expected.put("QuakeNet","QuakeNet");
        expected.put("Rizon","Rizon"); expected.put("SimosNap","SimosNap");
        expected.put("Snoonet","Snoonet"); expected.put("SwiftIRC","SwiftIRC");
        expected.put("Undernet","UnderNet"); expected.put("hackint","hackint");
        for(java.util.Map.Entry<String,String> item:expected.entrySet())
            assertEquals(item.getKey(),item.getValue(),
                    IrcNetworkCatalog.networkForProfile(context,item.getKey()));
        assertEquals(expected.size(),14);
        assertEquals("",IrcNetworkCatalog.networkForProfile(context,"unlisted.example"));
    }
}
