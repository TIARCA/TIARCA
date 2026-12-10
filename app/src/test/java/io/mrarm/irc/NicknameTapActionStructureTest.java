package io.mrarm.irc;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertTrue;

/** Regression coverage for TIARCA-026 nickname tap behavior and settings wiring. */
public class NicknameTapActionStructureTest {

    @Test
    public void defaultKeepsExistingUserDetailsBehavior() throws IOException {
        String settings = read("app/settings.yml", "settings.yml");
        assertTrue(settings.contains("String nickTapAction = \"details\""));
        assertTrue(settings.contains("enum: [\"details\", \"insert_nick\", \"private\"]"));
    }

    @Test
    public void interfaceExposesChatInteractionChoice() throws IOException {
        String source = read(
                "app/src/main/java/io/mrarm/irc/setting/fragment/InterfaceSettingsFragment.java",
                "src/main/java/io/mrarm/irc/setting/fragment/InterfaceSettingsFragment.java");
        assertTrue(source.contains("pref_header_chat_interactions"));
        assertTrue(source.contains("PREF_NICK_TAP_ACTION"));
    }

    @Test
    public void nicknameTapCanReuseTabCompletionSemantics() throws IOException {
        String editText = read(
                "app/src/main/java/io/mrarm/irc/view/ChatAutoCompleteEditText.java",
                "src/main/java/io/mrarm/irc/view/ChatAutoCompleteEditText.java");
        assertTrue(editText.contains("terminateNickToken(nick.trim())"));
        assertTrue(editText.contains("getText().replace(start, end, value)"));

        String adapter = read(
                "app/src/main/java/io/mrarm/irc/chat/ChatMessagesAdapter.java",
                "src/main/java/io/mrarm/irc/chat/ChatMessagesAdapter.java");
        assertTrue(adapter.contains("handleNicknameTap(widget, nick)"));
        assertTrue(adapter.contains("insertNicknameAsTabCompletion(nick)"));
        assertTrue(adapter.contains("openDirectConversationForSharing"));
    }

    @Test
    public void avatarTapAndNicknameLongPressKeepExistingBehavior() throws IOException {
        String adapter = read(
                "app/src/main/java/io/mrarm/irc/chat/ChatMessagesAdapter.java",
                "src/main/java/io/mrarm/irc/chat/ChatMessagesAdapter.java");
        assertTrue(adapter.contains("mAvatar.setOnClickListener"));
        assertTrue(adapter.contains("showUserDetails(view, (String) tag)"));
        assertTrue(adapter.contains("public boolean onLongClick(@NonNull View widget)"));
        assertTrue(adapter.contains("NicknameContextMenu.show(widget.getContext()"));
    }

    @Test
    public void swipePreferencesAndActionRoutingAreWired() throws IOException {
        String settings = read("app/settings.yml", "settings.yml");
        assertTrue(settings.contains("nickSwipeRightChannelAction = \"reply\""));
        assertTrue(settings.contains("nickSwipeLeftChannelAction = \"private\""));
        assertTrue(settings.contains("nickSwipeRightPrivateAction = \"reply\""));
        assertTrue(settings.contains("nickSwipeLeftPrivateAction = \"whois\""));

        assertTrue(settings.contains("bodySwipeRightChannelAction = \"none\""));
        assertTrue(settings.contains("bodySwipeLeftChannelAction = \"none\""));
        assertTrue(settings.contains("bodySwipeRightPrivateAction = \"none\""));
        assertTrue(settings.contains("bodySwipeLeftPrivateAction = \"none\""));
        String adapter = read(
                "app/src/main/java/io/mrarm/irc/chat/ChatMessagesAdapter.java",
                "src/main/java/io/mrarm/irc/chat/ChatMessagesAdapter.java");
        assertTrue(adapter.contains("new SwipeableLongClickableSpan()"));
        assertTrue(adapter.contains("performQuickAction(widget.getContext()"));
        String ui = read(
                "app/src/main/java/io/mrarm/irc/setting/fragment/InterfaceSettingsFragment.java",
                "src/main/java/io/mrarm/irc/setting/fragment/InterfaceSettingsFragment.java");
        assertTrue(ui.contains("PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION"));
        assertTrue(ui.contains("PREF_NICK_SWIPE_LEFT_CHANNEL_ACTION"));
        assertTrue(ui.contains("PREF_NICK_SWIPE_RIGHT_PRIVATE_ACTION"));
        assertTrue(ui.contains("PREF_NICK_SWIPE_LEFT_PRIVATE_ACTION"));
        assertTrue(ui.contains("PREF_BODY_SWIPE_RIGHT_CHANNEL_ACTION"));
        assertTrue(ui.contains("PREF_BODY_SWIPE_LEFT_CHANNEL_ACTION"));
        assertTrue(ui.contains("PREF_BODY_SWIPE_RIGHT_PRIVATE_ACTION"));
        assertTrue(ui.contains("PREF_BODY_SWIPE_LEFT_PRIVATE_ACTION"));
    }

    private static String read(String rootPath, String modulePath) throws IOException {
        Path path = Paths.get(rootPath);
        if (!Files.exists(path))
            path = Paths.get(modulePath);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
