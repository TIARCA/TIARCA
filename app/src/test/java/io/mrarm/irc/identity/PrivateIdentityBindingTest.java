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


    @Test public void privateHistoryUsesAccountAnchorAcrossNicknameChangesAndExpiry() {
        io.mrarm.chatlib.android.storage.PrivateHistoryScope first=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","Marylean",now),IdentityArchive.generation());
        assertNotNull(first);
        assertTrue(first.owner.contains("/account/"));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope second=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_away","Marylean",now+1000),IdentityArchive.generation());
        assertEquals(first.owner,second.owner);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope reused=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean","someoneElse",now+2000),IdentityArchive.generation());
        assertFalse(reused.visibleOwners.contains(first.owner));
        archive.maintain(now+60L*86400000L,true);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope later=PrivateHistoryRouter.resolve(archive,
                sample("one",RFC,"Marylean_again","Marylean",now+60L*86400000L+1000),IdentityArchive.generation());
        assertEquals(first.owner,later.owner);
    }

    @Test public void privateHistoryProjectsStrongRelatedNodesAndHonorsBlockedEvidence() {
        IdentityRecognition.Sample first=sample("one",RFC,"First","*",now);
        IdentityRecognition.Sample next=sample("one",RFC,"Second","*",now+1000);
        io.mrarm.chatlib.android.storage.PrivateHistoryScope a=PrivateHistoryRouter.resolve(archive,first,IdentityArchive.generation());
        io.mrarm.chatlib.android.storage.PrivateHistoryScope b=PrivateHistoryRouter.resolve(archive,next,IdentityArchive.generation());
        assertNotEquals(a.owner,b.owner);
        assertTrue(b.visibleOwners.contains(a.owner));
        long node=archive.findObservationNode(next);
        for(IdentityRecognition.Key k:IdentityRecognition.keys(next))
            if(k.kind==IdentityRecognition.Kind.HOST_IDENT)archive.suppressKey(node,k.kind.name(),k.value,true);
        b=PrivateHistoryRouter.resolve(archive,next,IdentityArchive.generation());
        assertFalse(b.visibleOwners.contains(a.owner));
    }

    @Test public void replayCannotCreateLiveIdentityOwnership() {
        IdentityRecognition.Sample replay=sample("one",RFC,"OldReplay","acct",now);
        assertNull(PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation(),false));
        assertEquals(0,archive.findObservationNode(replay));
        io.mrarm.chatlib.android.storage.PrivateHistoryScope known=PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation());
        assertNotNull(known);
        assertEquals(known.owner,PrivateHistoryRouter.resolve(archive,replay,IdentityArchive.generation(),false).owner);
    }
}
