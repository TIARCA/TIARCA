package io.mrarm.irc.util;

import android.app.Application;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.widget.ImageView;

import java.util.Collections;
import java.util.UUID;

import io.mrarm.irc.R;
import io.mrarm.irc.ServerConnectionInfo;
import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.config.ServerConfigData;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class SimosnapAvatarBehaviorTest {

    @Test
    public void acceptsOnlySimosnapDomainsAndTheirSubdomains() {
        for (String host : new String[] { "simosnap.com", "irc.simosnap.com",
                "resurrection.simosnap.com", "irc.simosnap.org", "simosnap.org",
                " IRC.SIMOSNAP.COM " })
            assertTrue(host, SimosnapAvatarManager.isSupportedHost(host));
        for (String host : new String[] { "irc.libera.chat", "simosnap.example.org",
                "irc.simosnap.com.example.org", "notsimosnap.com", "", "127.0.0.1" })
            assertFalse(host, SimosnapAvatarManager.isSupportedHost(host));
        assertFalse(SimosnapAvatarManager.isSupportedHost(null));
        assertFalse(SimosnapAvatarManager.isSupported(null));
    }

    @Test
    public void otherNetworksCannotResolveWhoisOrKnownAccountsForAvatars() {
        ServerConnectionInfo connection = connectionFor("irc.libera.chat");
        assertNull(SimosnapAvatarManager.resolveAccount(connection, "Nick", "shared-account"));
        assertNull(SimosnapAvatarManager.getAccount(connection, "Nick"));
        assertNull(SimosnapAvatarManager.resolveAccount(null, "Nick", "shared-account"));
    }

    @Test
    public void simosnapWhoisAccountStillResolves() {
        assertEquals("shared-account", SimosnapAvatarManager.resolveAccount(
                connectionFor("irc.simosnap.com"), "Nick", "shared-account"));
    }

    @Test
    public void unsupportedNetworkClearsRecycledAvatarBeforeAnyLoad() {
        ImageView view = new ImageView(RuntimeEnvironment.getApplication());
        view.setImageDrawable(new ColorDrawable(Color.RED));
        view.setVisibility(View.VISIBLE);
        view.setTag(R.id.tag_simosnap_avatar_url, "previous-simosnap-request");
        int[] callbacks = { 0 };
        SimosnapAvatarLoader.load(view, connectionFor("irc.libera.chat"),
                "shared-account", true, loaded -> {
                    assertFalse(loaded);
                    callbacks[0]++;
                });
        assertEquals(1, callbacks[0]);
        assertNull(view.getDrawable());
        assertNull(view.getTag(R.id.tag_simosnap_avatar_url));
        assertEquals(View.GONE, view.getVisibility());
    }

    private static ServerConnectionInfo connectionFor(String host) {
        ServerConfigData config = new ServerConfigData();
        config.uuid = UUID.randomUUID();
        config.address = host;
        return new ServerConnectionInfo(
                new ServerConnectionManager(RuntimeEnvironment.getApplication()), config,
                null, null, Collections.emptyList());
    }

    @Test
    public void whoisAccountOverridesKnownWhoxAccount() {
        assertEquals("whois-account",
                SimosnapAvatarManager.chooseAccount("whox-account", "whois-account"));
    }

    @Test
    public void missingWhoisAccountKeepsKnownWhoxAccount() {
        assertEquals("whox-account",
                SimosnapAvatarManager.chooseAccount("whox-account", null));
        assertEquals("whox-account",
                SimosnapAvatarManager.chooseAccount("whox-account", ""));
    }

    @Test
    public void avatarReadsOnlyCurrentCentralIdentity() {
        io.mrarm.chatlib.irc.IrcIdentityCache cache=new io.mrarm.chatlib.irc.IrcIdentityCache();
        cache.note("Marylean","ident","host","Marylean");
        assertEquals("Marylean",SimosnapAvatarManager.observedAccount(cache,"MARYLEAN"));
        cache.rename("Marylean","Marylean_away");
        assertNull(SimosnapAvatarManager.observedAccount(cache,"Marylean"));
        assertEquals("Marylean",SimosnapAvatarManager.observedAccount(cache,"Marylean_away"));
        cache.note("Marylean","other","different.host","*");
        assertNull(SimosnapAvatarManager.observedAccount(cache,"Marylean"));
        cache.note("Marylean_away",null,null,"0");
        assertNull(SimosnapAvatarManager.observedAccount(cache,"Marylean_away"));
        cache.clear();
        assertNull(SimosnapAvatarManager.observedAccount(cache,"Marylean_away"));
        assertNull(SimosnapAvatarManager.chooseAccount("old","*"));
    }

    @Test
    public void oldMessageCannotBorrowAvatarFromReusedNick() {
        io.mrarm.chatlib.irc.IrcIdentityCache cache=new io.mrarm.chatlib.irc.IrcIdentityCache();
        cache.note("Nick","new","host","newAccount");
        io.mrarm.chatlib.dto.MessageSenderInfo old=new io.mrarm.chatlib.dto.MessageSenderInfo("Nick","old","host",null,null);
        assertNull(SimosnapAvatarManager.observedMessageAccount(cache,old));
        io.mrarm.chatlib.dto.MessageSenderInfo current=new io.mrarm.chatlib.dto.MessageSenderInfo("Nick","new","host",null,null,false,true,false,null);
        assertEquals("newAccount",SimosnapAvatarManager.observedMessageAccount(cache,current));
        io.mrarm.chatlib.dto.MessageSenderInfo stored=new io.mrarm.chatlib.dto.MessageSenderInfo("Nick","new","host",null,null);
        assertNull(SimosnapAvatarManager.observedMessageAccount(cache,stored));
        io.mrarm.chatlib.dto.MessageSenderInfo verified=new io.mrarm.chatlib.dto.MessageSenderInfo("Nick","new","host",null,null,false,false,false,"oldAccount");
        assertEquals("oldAccount",SimosnapAvatarManager.observedMessageAccount(cache,verified));
    }

    @Test
    public void largeAvatarFallsBackToThumbnailForSameAccount() {
        String[] urls = SimosnapAvatarLoader.getCandidateUrls("ExampleAccount", true);

        assertEquals(2, urls.length);
        assertTrue(urls[0].contains("/uploads/avatars/default/"));
        assertTrue(urls[1].contains("/uploads/avatars/40/"));
        assertEquals(urls[0].substring(urls[0].lastIndexOf('/') + 1),
                urls[1].substring(urls[1].lastIndexOf('/') + 1));
    }

    @Test
    public void thumbnailRequestDoesNotUseLargeEndpoint() {
        String[] urls = SimosnapAvatarLoader.getCandidateUrls("ExampleAccount", false);

        assertEquals(1, urls.length);
        assertTrue(urls[0].contains("/uploads/avatars/40/"));
    }

    @Test
    public void smallAndLargeUseSeparateBoundedCaches() {
        String[] urls=SimosnapAvatarLoader.getCandidateUrls("ExampleAccount",true);
        assertEquals(16*1024*1024,SimosnapAvatarLoader.SMALL_CACHE_BYTES);
        assertEquals(8*1024*1024,SimosnapAvatarLoader.LARGE_CACHE_BYTES);
        assertTrue(SimosnapAvatarLoader.cacheForUrl(urls[0])!=SimosnapAvatarLoader.cacheForUrl(urls[1]));
        assertTrue(SimosnapAvatarLoader.cacheForUrl(urls[1])==
                SimosnapAvatarLoader.cacheForUrl(SimosnapAvatarLoader.getCandidateUrls("Another",false)[0]));
    }

    @Test
    public void bitmapCacheEvictsLeastRecentlyUsedAndExpiresWithoutRefreshingAge() {
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(40,40,android.graphics.Bitmap.Config.ARGB_8888);
        SimosnapAvatarLoader.AvatarCache cache=new SimosnapAvatarLoader.AvatarCache(2*image.getByteCount());
        cache.put("a",image,10);
        cache.put("b",image,20);
        assertEquals(image,cache.get("a",30));
        cache.put("c",image,40);
        assertNull(cache.get("b",41));
        assertEquals(image,cache.get("a",SimosnapAvatarLoader.IMAGE_TTL_MS+9));
        assertNull(cache.get("a",SimosnapAvatarLoader.IMAGE_TTL_MS+10));
        assertEquals(image,cache.get("c",SimosnapAvatarLoader.IMAGE_TTL_MS+10));
    }

    @Test public void persistentCacheAgeNeverRenewsOnRead() throws Exception {
        java.io.File f=SimosnapAvatarLoader.diskFile(RuntimeEnvironment.getApplication(),
                SimosnapAvatarLoader.getCandidateUrls("cache-test",false)[0]);
        assertTrue(f.getParentFile().isDirectory()||f.getParentFile().mkdirs());
        try{
            java.nio.file.Files.write(f.toPath(),new byte[]{1});
            assertTrue(f.setLastModified(100000));
            assertEquals(500,SimosnapAvatarLoader.diskAge(f,100500));
            assertEquals(-1,SimosnapAvatarLoader.diskAge(f,100000+SimosnapAvatarLoader.IMAGE_TTL_MS));
            assertEquals(-1,SimosnapAvatarLoader.diskAge(f,99999));
        }finally{f.delete();}
    }

    @Test
    public void onlyConfirmedNotFoundIsNegativeCached() {
        assertTrue(SimosnapAvatarLoader.isPermanentMissingStatus(404));
        assertFalse(SimosnapAvatarLoader.isPermanentMissingStatus(500));
        assertFalse(SimosnapAvatarLoader.isPermanentMissingStatus(429));
        assertFalse(SimosnapAvatarLoader.isPermanentMissingStatus(200));
    }
}
