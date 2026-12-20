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

    @Test public void snapshotContainsCommittedArchiveAndDoesNotStopSubsequentWrites() throws Exception {
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(
                new IdentityRecognition.Event(sample("Alice",now))),IdentityArchive.generation()));
        java.io.File copy=java.io.File.createTempFile("identity-test-", ".db",context.getCacheDir());
        try {
            archive.snapshotTo(copy);
            try(android.database.sqlite.SQLiteDatabase database=android.database.sqlite.SQLiteDatabase.openDatabase(
                    copy.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                android.database.Cursor cursor=database.rawQuery("SELECT count(*) FROM observed_nodes",null)) {
                assertTrue(cursor.moveToFirst());assertEquals(1,cursor.getInt(0));
            }
            assertTrue(archive.recordRecognitionBatch(Collections.singletonList(
                    new IdentityRecognition.Event(sample("Bob",now+1))),IdentityArchive.generation()));
            assertTrue(archive.findObservationNode(sample("Bob",now+1))>0);
        } finally {assertTrue(copy.delete());}
    }

    @Test public void liveColorDoesNotNeedTheNextObservationOrRefreshItsDates() {
        long g=IdentityArchive.generation();
        IdentityRecognition.Sample first=sample("Alice",now-10000).withScope("live-one");
        long id=archive.liveColorId(first,g);
        assertTrue(id>0);
        IdentityRecognition.Sample latest=sample("Alice",now).withScope("live-one");
        assertNull(archive.historicalAppearance(latest,now,now));
        assertEquals(id,archive.liveColorId(latest,g));
        assertEquals(first.at,archive.readIdentity(archive.findObservationNode(first)).lastSeen);
        assertEquals(0,archive.liveColorId(latest,g-1));
        assertEquals(0,archive.liveColorId(sample("Alice",now),g));
    }

    @Test public void historicalAppearanceRequiresWholeVerifiedInterval(){
        IdentityRecognition.Sample first=sample("Alice",now-20000),last=sample("Alice",now-10000);
        archive.recordLiveRecognition(new IdentityRecognition.Event(first),IdentityArchive.generation());
        archive.recordLiveRecognition(new IdentityRecognition.Event(last),IdentityArchive.generation());
        IdentityRecognition.Sample middle=sample("Alice",now-15000);
        String[] result=archive.historicalAppearance(middle,first.at,last.at);
        assertNotNull(result);
        assertNull(result[0]);
        assertEquals(archive.findObservationNode(middle),Long.parseLong(result[1]));
        String[] photoOnly=archive.historicalAppearance(middle,first.at,last.at,false);
        assertNull(photoOnly[0]);
        assertNull(photoOnly[1]);
        assertNull(archive.historicalAppearance(middle,first.at-1,last.at));
        assertNull(archive.historicalAppearance(middle,first.at,last.at+1));
    }

    @Test public void recordingDoesNotRunGlobalRetentionAndExplicitMaintenanceStillDoes() {
        IdentityRecognition.Sample old=sample("Old",now-31L*86400000L);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(old)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(old);
        assertTrue(id>0);
        assertNotNull(archive.readIdentity(id));
        archive.maintain(now,true);
        assertNull(archive.readIdentity(id));
    }

    @Test public void accountPinRetainsOnlyMatchingNetworkAndMapping() {
        long at=now-31L*86400000L;
        IdentityRecognition.Sample retained=sample("Pinned",at);
        IdentityRecognition.Sample other=new IdentityRecognition.Sample("network-b",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Other","ident123","cloak.example","acct",at);
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(retained),
                new IdentityRecognition.Event(other)),IdentityArchive.generation()));
        long a=archive.findObservationNode(retained),b=archive.findObservationNode(other);
        assertTrue(a>0&&b>0&&a!=b);
        IdentityArchive.AccountAnchor account=archive.findAccountAnchor("network-a",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"acct");
        assertNotNull(account);
        archive.pinPrivateOwner("server",archive.archiveInstance()+"/account/"+account.id);
        assertTrue(archive.retained(a));
        assertFalse(archive.retained(b));
        archive.maintain(now,true);
        assertNotNull(archive.readIdentity(a));
        assertNull(archive.readIdentity(b));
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

    @Test public void moderationAliasesUseRecentVerifiedNodesRatherThanVolatileCache() {
        IdentityRecognition.Sample current=sample("Current",now);
        java.util.List<IdentityRecognition.Event> events=new java.util.ArrayList<>();
        events.add(new IdentityRecognition.Event(current));
        for (int i=0;i<12;i++)
            events.add(new IdentityRecognition.Event(sample("Former"+i,now-1000L*(i+1))));
        events.add(new IdentityRecognition.Event(sample("Expired",now-86_400_001L)));
        IdentityRecognition.Sample unrelated=new IdentityRecognition.Sample("other-network",
                io.mrarm.chatlib.irc.IRCCaseMapping.RFC1459,"Unrelated","ident2","other.example","other",now);
        events.add(new IdentityRecognition.Event(unrelated));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        long node=archive.findObservationNode(current);
        assertTrue(node>0);
        IdentityArchive.Candidates component=archive.relatedComplete(node,now);
        assertTrue(component.complete);
        archive.close();
        List<String> aliases=archive.recentModerationAliases(component.ids,"Current",now,512);
        assertEquals(12,aliases.size());
        for (int i=0;i<12;i++) assertEquals("Former"+i,aliases.get(i));
        assertFalse(aliases.contains("Expired"));assertFalse(aliases.contains("Unrelated"));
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

    @Test public void currentMaskIsSingletonAndPagingNeverInventsMoreRows() {
        IdentityRecognition.Sample s=sample("Nick",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(s)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(s);
        IdentityArchive.Snapshot snapshot=archive.readIdentity(id);
        assertTrue(snapshot.complete);
        assertEquals(1,snapshot.masks.size());
        assertEquals("Nick",snapshot.masks.get(0).nick);
        assertEquals(snapshot.masks.get(0).nick,archive.readMasks(id,0,1).get(0).nick);
        assertTrue(archive.readMasks(id,1,1).isEmpty());
    }
}
