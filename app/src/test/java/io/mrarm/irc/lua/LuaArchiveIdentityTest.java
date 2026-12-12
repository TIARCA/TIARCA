package io.mrarm.irc.lua;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import io.mrarm.irc.identity.IdentityArchive;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.identity.IdentityRecognition;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class LuaArchiveIdentityTest {
    private Context context;
    private IdentityArchive archive;
    private long now;
    private static final String NET = IdentityRecognition.SIMOSNAP;
    private static final IRCCaseMapping MAPPING = IRCCaseMapping.RFC1459;

    @Before public void setup() {
        context = ApplicationProvider.getApplicationContext();
        archive = IdentityArchive.get(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context, true);
        now = System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION).commit();
    }
    private IdentityRecognition.Sample observation(String net, String nick, String ident, String host, String account) {
        return new IdentityRecognition.Sample(net, MAPPING, nick, ident, host, account, now);
    }
    private String[] capture(String ident, String host, String account) {
        return LuaArchiveIdentity.capture(context, new String[]{ident, host, "", account, ""}, NET, MAPPING);
    }
    @Test public void metadataKeepsNodeAndAccountNamespacesSeparate() {
        assertEquals("ok|3|9|7|2,9,10", LuaArchiveIdentity.encode(3,9,7,
                Arrays.asList(10L,9L,2L)));
    }
    @Test public void incompleteOrOversizeNeverLooksAuthoritative() {
        assertEquals("incomplete|3|0|0|", LuaArchiveIdentity.encode(3,9,0,
                Collections.singletonList(2L)));
        assertEquals("incomplete|3|0|0|", LuaArchiveIdentity.encode(3,9,0,
                Collections.nCopies(65,9L)));
    }
    @Test public void actualGraphUsesScopedEvidenceNotHostAlone() {
        IdentityRecognition.Sample a = observation(NET, "Alice", "abcde", "same.example", "acct");
        IdentityRecognition.Sample b = observation(NET, "Alice2", "abcde", "same.example", "");
        IdentityRecognition.Sample unrelated = observation(NET, "Bob", "different", "same.example", "");
        IdentityRecognition.Sample foreign = observation("endpoint:other", "Alice", "abcde", "same.example", "acct");
        assertTrue(archive.recordRecognitionBatch(Arrays.asList(new IdentityRecognition.Event(a),
                new IdentityRecognition.Event(b), new IdentityRecognition.Event(unrelated),
                new IdentityRecognition.Event(foreign)), IdentityArchive.generation()));
        long aId = archive.findObservationNode(a), bId = archive.findObservationNode(b);
        long anchor = archive.findAccountAnchor(NET, MAPPING, "acct").id;
        String[] captured = capture("abcde", "same.example", "acct");
        String actual = new LuaArchiveIdentity().sample(context, captured, "Alice", now / 1000);
        assertEquals(LuaArchiveIdentity.encode(IdentityArchive.generation(), aId, anchor,
                Arrays.asList(aId, bId)), actual);
        assertTrue(LuaArchiveIdentity.current(context, actual));
        IdentityArchive.Evidence edge = archive.related(aId, now, 64).evidence.get(0);
        archive.suppressKey(aId, edge.kind, edge.key, true);
        assertEquals(LuaArchiveIdentity.encode(IdentityArchive.generation(), aId, anchor,
                Collections.singletonList(aId)),
                new LuaArchiveIdentity().sample(context, captured, "Alice", now / 1000));
    }
    @Test public void nativeNamespaceSurvivesReopenButNotClearAndHonorsSuppression() {
        LuaArchiveIdentity bridge = new LuaArchiveIdentity();
        String[] captured = capture("abcde", "same.example", "acct");
        assertFalse(IdentityArchive.exists(context));
        String first = bridge.resolve(context, captured, "Alice", now / 1000);
        String[] initial = first.split("\\|", -1);
        assertEquals(7, initial.length);
        assertEquals("native", initial[0]);
        assertEquals(36, initial[3].length());
        assertEquals("3", initial[5]);
        assertEquals(initial[4], initial[6]);
        assertTrue(LuaArchiveIdentity.currentNative(context, first));
        long node = Long.parseLong(initial[4]);
        IdentityRecognition.Sample b = observation(NET, "Bob", "abcde", "same.example", "");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(b)),
                IdentityArchive.generation()));
        long other = archive.findObservationNode(b);
        String joined = bridge.resolve(context, captured, "Alice", now / 1000);
        assertTrue(Arrays.asList(joined.split("\\|")[6].split(",")).contains(Long.toString(other)));
        IdentityArchive.Evidence edge = archive.related(node, System.currentTimeMillis(), 64).evidence.get(0);
        archive.suppressKey(node, edge.kind, edge.key, true);
        assertFalse(LuaArchiveIdentity.currentNative(context, joined));
        String split = bridge.resolve(context, captured, "Alice", now / 1000);
        assertEquals(initial[4], split.split("\\|")[6]);
        assertEquals("1", split.split("\\|")[5]);
        archive.close();
        assertEquals(initial[3], archive.archiveInstance());
        assertTrue(archive.clear());
        assertFalse(LuaArchiveIdentity.currentNative(context, split));
        assertEquals("0", bridge.resolve(context, captured, "Alice", now / 1000).split("\\|",-1)[4]);
        String recreated = bridge.resolve(context, capture("abcde", "same.example", "acct"), "Alice", now / 1000);
        assertNotEquals(initial[3], recreated.split("\\|")[3]);
    }
    @Test public void v6UpgradeAddsNamespaceWithoutChangingObservationIds() {
        IdentityRecognition.Sample a = observation(NET,"Alice","abcde","same.example","acct");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(a)),
                IdentityArchive.generation()));
        long id=archive.findObservationNode(a);
        archive.close();
        java.io.File file=new java.io.File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE identity_metadata");
            db.setVersion(6);
        }
        assertEquals(id,archive.findObservationNode(a));
        String namespace=archive.archiveInstance();
        assertNotNull(namespace);
        assertEquals(36,namespace.length());
        archive.close();
        assertEquals(namespace,archive.archiveInstance());
    }
    @Test public void nativeBridgeUsesOneAnchorForLiveSegmentAliases() {
        LuaArchiveIdentity bridge=new LuaArchiveIdentity();
        String[] first=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","",""},NET,MAPPING,"transport:1");
        String[] second=LuaArchiveIdentity.capture(context,new String[]{"abcdef","host","","acct",""},NET,MAPPING,"transport:1");
        String a=bridge.resolve(context,first,"Alice",now/1000);
        String b=bridge.resolve(context,second,"Bob",now/1000);
        assertNotEquals("0",a.split("\\|",-1)[4]);
        assertEquals(a.split("\\|",-1)[4],b.split("\\|",-1)[4]);
        assertEquals(1,b.split("\\|",-1)[6].split(",").length);
    }

    @Test public void noArchiveCreationAndClearInvalidatesCapturedSender() {
        String[] captured = capture("abcde", "same.example", "");
        long generation = IdentityArchive.generation();
        assertFalse(IdentityArchive.exists(context));
        assertEquals("missing|" + generation + "|0|0|",
                new LuaArchiveIdentity().sample(context, captured, "Alice", now / 1000));
        assertFalse(IdentityArchive.exists(context));
        archive.clear();
        assertNull(new LuaArchiveIdentity().sample(context, captured, "Alice", now / 1000));
        assertFalse(LuaArchiveIdentity.current(context, "ok|" + generation + "|1|0|1"));
        IdentityArchiveSettings.setEnabled(context, false);
        assertEquals(5, capture("abcde", "same.example", "").length);
    }
}
