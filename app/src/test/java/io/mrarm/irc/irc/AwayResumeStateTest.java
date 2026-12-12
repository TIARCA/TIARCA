package io.mrarm.irc.irc;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class AwayResumeStateTest {
    private Context context;
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

    @Before public void setup() {
        context = ApplicationProvider.getApplicationContext();
        AwayResumeState.clearAll(context);
    }
    @After public void cleanup() { AwayResumeState.clearAll(context); }

    @Test public void automaticRecoveryReadsExactlyTheConfirmedMessageAndNickname() {
        AwayResumeState.write(context, first, new AwayResumeState("A cena", "Nick_AFK"));
        AwayResumeState restored = AwayResumeState.read(context, first);
        assertNotNull(restored);
        assertEquals("A cena", restored.message);
        assertEquals("Nick_AFK", restored.nickname);
        assertNull(AwayResumeState.read(context, second));
    }

    @Test public void manualDisconnectClearsOnlyItsServerAndExplicitExitClearsAll() {
        AwayResumeState.write(context, first, new AwayResumeState("A cena", null));
        AwayResumeState.write(context, second, new AwayResumeState("Al lavoro", "Other_AFK"));
        AwayResumeState.clear(context, first);
        assertNull(AwayResumeState.read(context, first));
        assertNotNull(AwayResumeState.read(context, second));
        AwayResumeState.clearAll(context);
        assertNull(AwayResumeState.read(context, second));
    }

    @Test public void emptyAwayNeverBecomesRestorableAndTextIsSanitized() {
        AwayResumeState.write(context, first, new AwayResumeState("A cena\r\nNICK", "bad nick"));
        assertEquals("A cena  NICK", AwayResumeState.read(context, first).message);
        assertEquals("", AwayResumeState.read(context, first).nickname);
        AwayResumeState.write(context, first, new AwayResumeState("", null));
        assertNull(AwayResumeState.read(context, first));
    }
}
