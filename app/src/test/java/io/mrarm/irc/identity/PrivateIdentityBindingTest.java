package io.mrarm.irc.identity;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.File;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class PrivateIdentityBindingTest {
    private Context context;
    private IdentityArchive archive;
    private long now;
    private static final IRCCaseMapping RFC=IRCCaseMapping.RFC1459;

    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        archive=new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);
        IdentityArchiveSettings.setRetentionDays(context,30);
        now=System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION).commit();
    }
    private IdentityRecognition.Sample sample(String network,IRCCaseMapping mapping,String nick,String account,long at) {
        return new IdentityRecognition.Sample(network,mapping,nick,"ident","host",account,at);
    }
    private boolean remember(String server,String nick,String account,boolean allowCreate) {
        return archive.rememberPrivateAccount(server,sample("one",RFC,nick,account,now),
                IdentityArchive.generation(),allowCreate);
    }
    @Test public void noAutomaticOwnershipOfExistingUnboundHistory() {
        assertFalse(remember("server1","OldNick","acct",false));
        assertNull(archive.findPrivateBinding("server1","one",RFC,"OldNick"));
        assertTrue(remember("server1","OldNick","acct",true));
        assertTrue(remember("server1","oldnick","ACCT",false));
        assertNotNull(archive.findPrivateBinding("server1","one",RFC,"OLDNICK"));
    }
    @Test public void bindingSurvivesProcessAndTechnicalExpiryButIsScoped() {
        assertTrue(remember("server1","Nick[","A[cct",true));
        IdentityArchive.PrivateBinding b=archive.findPrivateBinding("server1","one",RFC,"nick{");
        assertNotNull(b);
        assertEquals("a{cct",b.account);
        assertEquals(archive.findAccountAnchor("one",RFC,"A[cct").id,b.accountId);
        archive.maintain(now+60L*86400000L,true);
        archive.close();
        assertEquals(b.accountId,archive.findPrivateBinding("server1","one",RFC,"Nick[").accountId);
        assertNull(archive.findPrivateBinding("server2","one",RFC,"Nick["));
        assertNull(archive.findPrivateBinding("server1","two",RFC,"Nick["));
        assertNull(archive.findPrivateBinding("server1","one",IRCCaseMapping.ASCII,"Nick["));
        assertTrue(archive.clear());
        assertNull(archive.findPrivateBinding("server1","one",RFC,"Nick["));
    }
    @Test public void conflictsAreStickyAndNeverReplaceAccount() {
        assertTrue(remember("server1","OldNick","acct",true));
        long id=archive.findPrivateBinding("server1","one",RFC,"OldNick").accountId;
        assertFalse(remember("server1","OldNick","different",false));
        IdentityArchive.PrivateBinding b=archive.findPrivateBinding("server1","one",RFC,"OldNick");
        assertTrue(b.conflicted);assertEquals(id,b.accountId);
        assertFalse(remember("server1","OldNick","acct",true));
        assertFalse(archive.canMovePrivateBinding("server1","one",RFC,"OldNick","NewNick",id,IdentityArchive.generation()));
        assertFalse(archive.movePrivateBinding("server1","one",RFC,"OldNick","NewNick",id,IdentityArchive.generation()));
    }
    @Test public void verifiedMovePreservesAnchorAndNeverOverwritesDestination() {
        assertTrue(remember("server1","OldNick","acct",true));
        assertTrue(remember("server1","Taken","acct",true));
        long id=archive.findPrivateBinding("server1","one",RFC,"OldNick").accountId;
        long g=IdentityArchive.generation();
        assertFalse(archive.canMovePrivateBinding("server1","one",RFC,"OldNick","Taken",id,g));
        assertFalse(archive.movePrivateBinding("server1","one",RFC,"OldNick","Taken",id,g));
        assertFalse(archive.movePrivateBinding("server1","one",RFC,"OldNick","NewNick",id+1,g));
        assertTrue(archive.movePrivateBinding("server1","one",RFC,"OldNick","NewNick",id,g));
        assertNull(archive.findPrivateBinding("server1","one",RFC,"OldNick"));
        assertEquals(id,archive.findPrivateBinding("server1","one",RFC,"NewNick").accountId);
        assertTrue(remember("server1","OldNick","other",true));
        assertNotEquals(id,archive.findPrivateBinding("server1","one",RFC,"OldNick").accountId);
    }
    @Test public void generationAndAuthenticatedMaskRequired() {
        long g=IdentityArchive.generation();
        assertFalse(remember("server1","Nick","*",true));
        assertFalse(remember("server1","Nick","0",true));
        assertFalse(archive.rememberPrivateAccount("server1",
                new IdentityRecognition.Sample("one",RFC,"Nick",null,null,"acct",now),g,true));
        archive.clear();
        assertFalse(archive.rememberPrivateAccount("server1",sample("one",RFC,"Nick","acct",now),g,true));
        assertNull(archive.findPrivateBinding("server1","one",RFC,"Nick"));
    }
    @Test public void migrateV5WithoutGuessingPrivateBindingsFromAccountArchive() {
        IdentityRecognition.Sample observed=sample("one",RFC,"Nick","acct",now);
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(observed)),
                IdentityArchive.generation()));
        long node=archive.findObservationNode(observed);
        long anchor=archive.findAccountAnchor("one",RFC,"acct").id;
        archive.close();
        File file=new File(context.getNoBackupFilesDir(),"irc-identities.db");
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TABLE private_query_accounts");
            db.setVersion(5);
        }
        assertNull(archive.findPrivateBinding("server1","one",RFC,"Nick"));
        assertEquals(node,archive.findObservationNode(observed));
        assertEquals(anchor,archive.findAccountAnchor("one",RFC,"acct").id);
        assertTrue(remember("server1","Nick","acct",true));
        assertEquals(anchor,archive.findPrivateBinding("server1","one",RFC,"Nick").accountId);
    }
}
