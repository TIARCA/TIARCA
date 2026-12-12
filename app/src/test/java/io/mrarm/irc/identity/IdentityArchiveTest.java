package io.mrarm.irc.identity;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class IdentityArchiveTest {
    private Context context;
    private IdentityArchive archive;
    private long now;

    @Before public void setup() {
        context = ApplicationProvider.getApplicationContext();
        archive = new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context, true);
        IdentityArchiveSettings.setRetentionDays(context, 30);
        now = System.currentTimeMillis();
    }

    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION).commit();
    }

    private IdentityRecognition.Sample sample(String nick,long at) {
        return new IdentityRecognition.Sample("network-a",io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,
                nick,"ident123","cloak.example","acct",at);
    }

    @Test public void disabledByDefaultAndNoPassiveCollectionWhenDisabled() {
        io.mrarm.irc.util.DefaultPreferences.get(context).edit().remove(IdentityArchiveSettings.ENABLED)
                .remove(IdentityArchiveSettings.RETENTION).commit();
        assertFalse(IdentityArchiveSettings.isEnabled(context));
        assertEquals(30,IdentityArchiveSettings.retentionDays(context));
        assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample("Nick",now))),
                IdentityArchive.generation()));
        assertFalse(IdentityArchive.exists(context));
    }

    @Test public void deduplicatesAndPreservesTimeAcrossReopen() {
        IdentityRecognition.Sample first=sample("Nick",now);
        IdentityRecognition.Sample later=sample("Nick",now+1000);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(later),
                new IdentityRecognition.Event(first)),IdentityArchive.generation()));
        long id=archive.findObservationNode(first);
        assertTrue(id>0);
        assertEquals(1,archive.readIdentity(id).masks.size());
        assertEquals(now,archive.readIdentity(id).masks.get(0).firstSeen);
        assertEquals(now+1000,archive.readIdentity(id).masks.get(0).lastSeen);
        archive.close();
        assertEquals(id,archive.readIdentity(id).id);
        assertTrue(archive.clear());
        assertNull(archive.readIdentity(id));
    }
}
