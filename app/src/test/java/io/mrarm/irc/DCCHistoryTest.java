package io.mrarm.irc;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class DCCHistoryTest {
    @Test public void stablePagesAndDeletionNotifications() {
        Context context = ApplicationProvider.getApplicationContext();
        DCCHistory history = new DCCHistory(context);
        AtomicInteger deleted = new AtomicInteger();
        history.addListener(new DCCHistory.HistoryListener() {
            @Override public void onHistoryEntryCreated(DCCHistory.Entry entry) { }
            @Override public void onHistoryEntryRemoved(long id) { deleted.incrementAndGet(); }
        });
        long first = -1, last = -1;
        for (int i = 0; i < 70; i++) {
            DCCHistory.Entry entry = new DCCHistory.Entry();
            entry.date = new Date(1234);
            entry.serverUUID = UUID.randomUUID();
            entry.fileName = "file" + i;
            history.addEntry(entry);
            if (i == 0) first = entry.entryId;
            last = entry.entryId;
        }
        assertEquals(70, history.getEntryCount());
        assertEquals(last, history.getEntries(0, 32).get(0).entryId);
        assertEquals(first, history.getEntries(64, 32).get(5).entryId);
        history.removeEntry(first);
        history.removeEntry(first);
        assertEquals(1, deleted.get());
        assertEquals(69, history.getEntryCount());
        assertEquals(5, history.getEntries(64, 32).size());
    }
}
