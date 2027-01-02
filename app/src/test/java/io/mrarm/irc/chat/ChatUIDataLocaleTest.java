package io.mrarm.irc.chat;

import java.util.Locale;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChatUIDataLocaleTest {

    @Test
    public void channelKeysRemainStableWhenDefaultLocaleChanges() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.US);
            ChatUIData data = new ChatUIData();
            ChannelUIData channel = data.getOrCreateChannelData("#IRC");

            Locale.setDefault(new Locale("tr", "TR"));
            assertSame(channel, data.getChannelData("#IRC"));
            assertSame(channel, data.getOrCreateChannelData("#irc"));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    public void privateQueryRenamePreservesStateUnderTurkishLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            ChatUIData data = new ChatUIData();
            ChannelUIData query = data.getOrCreateChannelData("AliceI");

            assertSame(query, data.getChannelData("alicei"));
            data.renameChannel("alicei", "Irene");
            assertNull(data.getChannelData("AliceI"));
            assertSame(query, data.getChannelData("irene"));
        } finally {
            Locale.setDefault(original);
        }
    }
}
