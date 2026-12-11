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

    private IdentityArchive.Observation observation(long id, String nick, String account, long time) {
        return new IdentityArchive.Observation(id,nick,"ident123","cloak.example",account,time);
    }

    @Test public void disabledByDefaultAndNoCollectionWhenDisabled() {
        io.mrarm.irc.util.DefaultPreferences.get(context).edit().remove(IdentityArchiveSettings.ENABLED)
                .remove(IdentityArchiveSettings.RETENTION).commit();
        assertFalse(IdentityArchiveSettings.isEnabled(context));
        assertEquals(30,IdentityArchiveSettings.retentionDays(context));
        assertEquals(0,archive.createIdentity("network-a",now));
        assertFalse(archive.recordBatch(Collections.singletonList(observation(1,"Nick","acct",now))));
    }

    @Test public void deduplicatesAndPreservesTimeAcrossReopen() {
        long id = archive.createIdentity("network-a",now);
        assertTrue(archive.recordBatch(Arrays.asList(observation(id,"Nick","acct",now+1000),
                observation(id,"Nick","acct",now))));
        assertEquals(1,archive.readIdentity(id).masks.size());
        assertEquals(now,archive.readIdentity(id).masks.get(0).firstSeen);
        assertEquals(now+1000,archive.readIdentity(id).masks.get(0).lastSeen);
        archive.close();
        assertEquals(id,archive.readIdentity(id).id);
        assertEquals(Collections.singletonList(id),archive.findAccount("network-a","acct",0,10));
        assertTrue(archive.findAccount("network-b","acct",0,10).isEmpty());
    }

    @Test public void noImplicitMergeEvenWithSameAccountOrMask() {
        long a = archive.createIdentity("network-a",now);
        long b = archive.createIdentity("network-a",now);
        long c = archive.createIdentity("network-b",now);
        archive.recordBatch(Arrays.asList(observation(a,"Nick","acct",now),
                observation(b,"Nick","acct",now),observation(c,"Nick","acct",now)));
        assertNotEquals(a,b);
        assertEquals(Arrays.asList(a,b),archive.findAccount("network-a","acct",0,10));
        assertEquals(Collections.singletonList(c),archive.findAccount("network-b","acct",0,10));
    }

    @Test public void technicalExpiryIsIndependentOfAccountAndLatestOtherMask() {
        long old = now-31L*86400000L;
        long a = archive.createIdentity("network-a",old);
        long b = archive.createIdentity("network-a",old);
        archive.recordBatch(Arrays.asList(observation(a,"Old","acct",old),
                observation(a,"New","acct",now),observation(b,"Guest","*",old)));
        archive.maintain(now,true);
        assertEquals(1,archive.readIdentity(a).masks.size());
        assertEquals("New",archive.readIdentity(a).masks.get(0).nick);
        assertEquals(Collections.singletonList(a),archive.findAccount("network-a","acct",0,10));
        assertNull(archive.readIdentity(b));
        IdentityArchive.AccountAnchor anchor=archive.findAccountAnchor("network-a",null,"acct");
        assertNotNull(anchor);
        archive.maintain(now+31L*86400000L,true);
        assertNull(archive.readIdentity(a));
        assertTrue(archive.findAccount("network-a","acct",0,10).isEmpty());
        assertEquals(anchor.id,archive.findAccountAnchor("network-a",null,"acct").id);
    }

    @Test public void batchRollsBackOnUnknownIdAndCacheInvalidates() {
        long id = archive.createIdentity("network-a",now);
        assertTrue(archive.readIdentity(id).masks.isEmpty());
        try {
            archive.recordBatch(Arrays.asList(observation(id,"Nick","acct",now),
                    observation(id+9999,"Other","acct",now)));
            fail("Expected foreign key rejection");
        } catch (android.database.sqlite.SQLiteConstraintException expected) {}
        assertTrue(archive.readIdentity(id).masks.isEmpty());
        archive.recordBatch(Collections.singletonList(observation(id,"Nick","acct",now)));
        assertEquals(1,archive.readIdentity(id).masks.size());
        archive.recordBatch(Collections.singletonList(observation(id,"New","acct",now+1000)));
        assertEquals(2,archive.readIdentity(id).masks.size());
    }

    @Test public void oversizedIdentityUsesPagingAndClearDropsAllData() {
        long id = archive.createIdentity("network-a",now);
        java.util.ArrayList<IdentityArchive.Observation> batch = new java.util.ArrayList<>();
        for (int n=0;n<150;n++) batch.add(observation(id,"Nick"+n,"acct",now+n));
        archive.recordBatch(batch);
        assertFalse(archive.readIdentity(id).complete);
        assertEquals(128,archive.readIdentity(id).masks.size());
        assertEquals(22,archive.readMasks(id,128,128).size());
        assertTrue(archive.clear());
        assertNull(archive.readIdentity(id));
        assertTrue(archive.findAccount("network-a","acct",0,10).isEmpty());
    }
}
