package io.mrarm.irc;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import static org.junit.Assert.*;

public class IdentityArchiveBrowserStructureTest {
    private static String read(String path) throws Exception {
        Path p=Paths.get("app",path);
        if(!Files.exists(p))p=Paths.get(path);
        return new String(Files.readAllBytes(p),StandardCharsets.UTF_8);
    }

    @Test public void allEntryPointsOpenTheSameBrowser() throws Exception {
        String menu=read("src/main/java/io/mrarm/irc/dialog/NicknameContextMenu.java");
        String whois=read("src/main/java/io/mrarm/irc/dialog/UserBottomSheetDialog.java");
        String storage=read("src/main/java/io/mrarm/irc/StorageSettingsAdapter.java");
        assertTrue(menu.contains("IdentityArchiveBrowser.show(context,archiveNetwork,targetNick)"));
        assertTrue(whois.contains("IdentityArchiveBrowser.show(mContext,network,mNick)"));
        assertTrue(storage.contains("IdentityArchiveBrowser.show(ctx,null,null)"));
        String browser=read("src/main/java/io/mrarm/irc/dialog/IdentityArchiveBrowser.java");
        assertTrue(browser.contains("AppExecutors.IO.execute"));
        assertTrue(browser.contains("expected!=IdentityArchive.generation()"));
        assertTrue(browser.contains("a.readConsolidatedIdentity(id)"));
        assertTrue(browser.contains("a.removeConsolidatedValue(id,value.type,value.value)"));
        assertTrue(browser.contains("a.searchConsolidated(network,f,q,exact,from,PAGE)"));
        assertFalse(browser.contains("readIdentity("));
        assertFalse(browser.contains("readAccountAnchor("));
        assertFalse(browser.contains("relatedComplete("));
        assertFalse(browser.contains("inspectMemberships("));
        assertFalse(browser.contains("setMembershipBlocked("));
        assertFalse(browser.contains("identity_browser_node_title,m.other"));
        assertFalse(menu.contains("confirmPrivateHistoryAccount"));
        assertFalse(menu.contains("private_identity_bind_"));
        String connection=read("src/main/java/io/mrarm/irc/ServerConnectionInfo.java");
        assertFalse(connection.contains("confirmPrivateHistoryAccount"));
        assertFalse(connection.contains("private_identity_bind_"));
        assertTrue(connection.contains("setPrivateHistoryRouter("));
        assertFalse(connection.contains("queuePrivateBinding("));
        assertFalse(connection.contains("renamePrivateConversation("));
        assertTrue(browser.contains("setOnLongClickListener"));
        assertTrue(browser.contains("setPrimaryClip"));
        assertTrue(browser.contains("extends ThemedActivity"));
        assertTrue(browser.contains("HorizontalScrollView"));
        assertTrue(browser.contains("row.expanded=!row.expanded"));
        assertTrue(browser.contains("R.drawable.ic_content_copy"));
        for(String field:new String[]{"nick","ident","host","account"})
            assertTrue(browser.contains("R.string.identity_browser_field_"+field));
        assertTrue(browser.contains("copyOnHold(value,raw)"));
        assertTrue(browser.contains("button.setOnClickListener(v->copyValue(raw))"));
        assertFalse(browser.contains("fullMask("));
        assertFalse(browser.contains("SOFT_INPUT_ADJUST_RESIZE"));
        String manifest=read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains("android:name=\".dialog.IdentityArchiveBrowser\"\n            android:exported=\"false\""));
        assertFalse(browser.contains("R.string.identity_browser_intro"));
        assertTrue(storage.contains("IdentityArchiveBrowser.confirmReset"));
        String sender=read("src/main/java/io/mrarm/irc/chat/ChatFragmentSendMessageHelper.java");
        assertTrue(sender.contains("IdentityArchiveBrowser.confirmReset(mContext,null)"));
        assertTrue(sender.indexOf("IdentityArchiveBrowser.confirmReset(mContext,null)")<
                sender.indexOf("sendCurrentReply(text);"));
        assertFalse(browser.contains("sendWhois("));
        assertFalse(browser.contains("sendCommandRaw("));
        assertFalse(browser.contains("joinChannels("));
    }
}
