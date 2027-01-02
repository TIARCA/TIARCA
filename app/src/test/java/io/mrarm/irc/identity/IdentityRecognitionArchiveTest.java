package io.mrarm.irc.identity;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

/**
 * Identity archive contract tests for the final consolidated model in
 * docs/tasks/IEv2.md. Former graph candidate/link/suppression tests are
 * expressed as OR-key matching, permanent consolidation and role-aware key
 * removal. Former v13/v17/v19 migration tests are deliberately retired: the
 * approved cutover resets legacy identity history instead of converting it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=33)
public class IdentityRecognitionArchiveTest {
    private Context context;
    private IdentityArchive archive;
    private long now;
    private static final long DAY=86400000L;

    @Before public void setup() {
        context=ApplicationProvider.getApplicationContext();
        archive=new IdentityArchive(context);
        archive.clear();
        IdentityArchiveSettings.setEnabled(context,true);
        IdentityArchiveSettings.setRetentionDays(context,30);
        IdentityArchiveSettings.setExpiryDays(context,30);
        now=System.currentTimeMillis();
    }
    @After public void cleanup() {
        archive.clear();
        io.mrarm.irc.util.DefaultPreferences.get(context).edit()
                .remove(IdentityArchiveSettings.ENABLED).remove(IdentityArchiveSettings.RETENTION)
                .remove(IdentityArchiveSettings.EXPIRY_DAYS).commit();
    }
    private IdentityRecognition.Sample s(String network,String nick,String ident,String host,String account,long at) {
        return new IdentityRecognition.Sample(network,IRCCaseMapping.RFC1459,nick,ident,host,account,at);
    }
    private void write(IdentityRecognition.Sample... samples) {
        List<IdentityRecognition.Event> events=new ArrayList<>();
        for(IdentityRecognition.Sample sample:samples)events.add(new IdentityRecognition.Event(sample));
        assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
    }
    private long id(IdentityRecognition.Sample sample) {
        return archive.findConsolidatedIdentity(sample,sample.at);
    }
    private SQLiteDatabase openDb(int mode) {
        return SQLiteDatabase.openDatabase(new File(context.getNoBackupFilesDir(),"irc-identities.db").getPath(),null,mode);
    }
    private void markInventoryReady() {
    }
    private void writeBatches(IdentityRecognition.Sample[] samples) {
        for(int start=0;start<samples.length;start+=100) {
            int end=Math.min(samples.length,start+100);
            write(java.util.Arrays.copyOfRange(samples,start,end));
        }
    }
    private static int scalar(SQLiteDatabase db,String sql,String... args) {
        try(Cursor c=db.rawQuery(sql,args)){assertTrue(c.moveToFirst());return c.getInt(0);}
    }
    @Test public void ie2KeysMergeTransitivelyAndRemainNetworkScoped() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host-a","first-account",now).withRealname("Alice Example");
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host-b","second-account",now+1000).withRealname("Bob Example");
        IdentityRecognition.Sample c=s("one","Bob","abcdef","host-b","third-account",now+2000);
        IdentityRecognition.Sample otherNetwork=s("two","Bob","abcdef","host-b","third-account",now+3000);
        write(a,b,c,otherNetwork);
        long canonical=archive.canonicalConsolidatedIdentity(id(a));
        assertTrue(canonical>0);
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(b)));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(c)));
        assertNotEquals(canonical,archive.canonicalConsolidatedIdentity(id(otherNetwork)));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY);
            Cursor rows=db.rawQuery("SELECT count(*),count(DISTINCT identity_id) FROM ie2_recognition_keys WHERE identity_id=?",
                    new String[]{Long.toString(canonical)})) {
            assertTrue(rows.moveToFirst());
            assertTrue("actual recognition keys were retained",rows.getInt(0)>=7);
            assertEquals(1,rows.getInt(1));
        }
        assertEquals("alice",archive.readConsolidatedIdentity(canonical).value(IdentityArchiveV2Schema.VALUE_NICK));
        assertTrue(archive.consolidatedValues(canonical).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_REALNAME&&v.value.equals("Alice Example")));
        assertTrue(archive.consolidatedValues(canonical).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_REALNAME&&v.value.equals("Bob Example")));
    }

    @Test public void ie2IdentityWritesRollbackWithFaultOnTheV2Schema() {
        IdentityRecognition.Sample seed=s("seed","Seed","seedIdent","seed.host",null,now);
        write(seed);
        int networks,identities,keys,values,atoms;
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            networks=scalar(db,"SELECT count(*) FROM ie2_networks");
            identities=scalar(db,"SELECT count(*) FROM ie2_identities");
            keys=scalar(db,"SELECT count(*) FROM ie2_recognition_keys");
            values=scalar(db,"SELECT count(*) FROM ie2_identity_values");
            atoms=scalar(db,"SELECT count(*) FROM ie2_atoms");
        }
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host-a","acct",now)
                .withRealname("Alice Example");
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TRIGGER fail_ie2_value BEFORE INSERT ON ie2_identity_values "
                    +"BEGIN SELECT RAISE(ABORT,'ie2 injected write failure'); END");
        }
        try {
            archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),
                    IdentityArchive.generation());
            fail("IEv2 value fault must abort the complete observation transaction");
        } catch(SQLiteConstraintException expected) {
            assertTrue(expected.getMessage().contains("ie2 injected write failure"));
        }
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TRIGGER fail_ie2_value");
            assertEquals(networks,scalar(db,"SELECT count(*) FROM ie2_networks"));
            assertEquals(identities,scalar(db,"SELECT count(*) FROM ie2_identities"));
            assertEquals(keys,scalar(db,"SELECT count(*) FROM ie2_recognition_keys"));
            assertEquals(values,scalar(db,"SELECT count(*) FROM ie2_identity_values"));
            assertEquals(atoms,scalar(db,"SELECT count(*) FROM ie2_atoms"));
        }
        assertEquals(0,id(sample));
    }

    @Test public void describeEveryLongCloakKeyWithoutUsingOldArity() {
        IdentityRecognition.Sample sample=s(IdentityRecognition.SIMOSNAP,"Clarice","abcdef",
                "SimosNap-a.b.c.d.e.IP",null,now);
        List<IdentityRecognition.Key> ip=new ArrayList<>();
        for(IdentityRecognition.Key key:IdentityRecognition.keys(sample))
            if(key.kind==IdentityRecognition.Kind.IDENT_IP1||key.kind==IdentityRecognition.Kind.NICK_IP1)ip.add(key);
        assertEquals(2,ip.size());
        for(IdentityRecognition.Key key:ip) {
            String[] projected=IdentityRecognition.unpack(key.parts[key.parts.length-1],3);
            assertEquals("6",projected[0]);
            assertTrue(projected[1].equals("d")||projected[1].equals("e"));
            assertEquals("e",projected[2]);
        }
        assertTrue(IdentityRecognition.keys(sample).stream().noneMatch(key->key.kind.name().contains("IP2")));
    }

    @Test public void candidatesPreserveDistinctAccountsAndNetworkBoundaries() {
        IdentityRecognition.Sample a=s("one","Alice","identA","host1","account1",now);
        IdentityRecognition.Sample b=s("one","Alice","identB","host2","account2",now+1);
        IdentityRecognition.Sample c=s("two","Alice","identA","host1","account1",now+2);
        write(a,b,c);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(a)),archive.canonicalConsolidatedIdentity(id(b)));
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(a)),archive.canonicalConsolidatedIdentity(id(c)));
        IdentityRecognition.Sample sameAccount=s("one","SomeoneElse","otherIdent","other.host","account1",now+3);
        write(sameAccount);
        assertEquals(archive.canonicalConsolidatedIdentity(id(a)),
                archive.canonicalConsolidatedIdentity(id(sameAccount)));
    }

    @Test public void removingEvidenceDoesNotSplitAnAlreadyMergedIdentity() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host-a","account-a",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host-b","account-b",now+1);
        write(a,b);
        long canonical=archive.canonicalConsolidatedIdentity(id(a));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(b)));
        assertTrue(archive.removeConsolidatedValue(canonical,IdentityArchiveV2Schema.VALUE_IDENT,"abcdef"));
        assertTrue(archive.hasConsolidatedIdentity(canonical));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(a)));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(b)));
        assertFalse(archive.consolidatedValues(canonical).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_IDENT&&v.value.equals("abcdef")));
    }

    @Test public void explicitNickChangeKeepsContinuityOnlyWithinTheLiveSession() {
        IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Guest1","distinctOld","old.host","*",now,"session:trusted");
        IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Guest2","distinctNew","new.host","*",now,"session:trusted");
        assertTrue(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,after,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation()));
        assertEquals(archive.canonicalConsolidatedIdentity(id(before)),archive.canonicalConsolidatedIdentity(id(after)));
        IdentityRecognition.Sample unrelated=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Guest1","differentIdent","different.host","otherAccount",now+1,"session:other");
        write(unrelated);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(after)),archive.canonicalConsolidatedIdentity(id(unrelated)));
        IdentityRecognition.Sample mismatchedBefore=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Old","oldIdent","old.host","*",now+2,"session:a");
        IdentityRecognition.Sample mismatchedAfter=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "New","newIdent","new.host","*",now+2,"session:b");
        archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(mismatchedBefore,mismatchedAfter,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation());
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(mismatchedBefore)),
                archive.canonicalConsolidatedIdentity(id(mismatchedAfter)));
    }

    @Test public void committedRecognitionCannotResolveExpiredEvidenceOrCrossNetworks() {
        IdentityRecognition.Sample old=s("one","Alice","abcdef","host1","account1",now-20*DAY);
        IdentityArchiveSettings.setRetentionDays(context,30);
        write(old);
        assertTrue(id(old)>0);
        IdentityArchiveSettings.setRetentionDays(context,15);

        archive.maintain(now,true);
        assertEquals(0,id(old));
        IdentityRecognition.Sample other=s("two","Alice","abcdef","host1","account1",now);
        IdentityRecognition.Sample fresh=s("one","Alice2","differentIdent","different.host","account2",now);
        write(other,fresh);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(other)),
                archive.canonicalConsolidatedIdentity(id(fresh)));
        assertEquals(0,id(old));
    }

    @Test public void technicalEvidenceExpiresIndependentlyAndDoesNotRefreshAccountlessKeys() {
        IdentityRecognition.Sample old=s("one","Alice","oldIdent","oldHost","oldAccount",now-20*DAY);
        IdentityRecognition.Sample fresh=s("one","Bob","newIdent","newHost","newAccount",now);
        IdentityArchiveSettings.setRetentionDays(context,30);
        write(old,fresh);
        IdentityArchiveSettings.setRetentionDays(context,15);
        long oldId=id(old),freshId=id(fresh);
        assertNotEquals(archive.canonicalConsolidatedIdentity(oldId),archive.canonicalConsolidatedIdentity(freshId));
        IdentityRecognition.Sample refresh=s("one","Bob","newIdent","newHost","newAccount",now+11*DAY);
        write(refresh);
        archive.maintain(now+11*DAY,true);
        assertEquals(0,archive.findConsolidatedIdentity(old,now+11*DAY));
        assertTrue(archive.findConsolidatedIdentity(refresh,now+11*DAY)>0);
    }

    @Test public void maintenanceFailureRollsBackV2ExpiryAndCanRetry() {
        IdentityRecognition.Sample expired=s("one","Expired","oldIdent","old.host",null,now-20*DAY);
        IdentityRecognition.Sample recent=s("one","Recent","newIdent","new.host",null,now);
        IdentityArchiveSettings.setRetentionDays(context,30);
        write(expired,recent);
        IdentityArchiveSettings.setRetentionDays(context,15);
        long expiredId=id(expired),recentId=id(recent);
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TRIGGER fail_ie2_prune BEFORE DELETE ON ie2_identities "
                    +"BEGIN SELECT RAISE(ABORT,'ie2 injected prune failure'); END");
        }
        try {

            archive.maintain(now,true);
            fail("Injected IEv2 prune failure must escape the maintenance transaction");
        } catch(android.database.sqlite.SQLiteException expected) {
            assertTrue(expected.getMessage().contains("ie2 injected prune failure"));
        }
        assertTrue(archive.hasConsolidatedIdentity(expiredId));
        assertTrue(archive.hasConsolidatedIdentity(recentId));
        assertTrue(archive.pendingPvtCleanupOwners().isEmpty());
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {db.execSQL("DROP TRIGGER fail_ie2_prune");}
        archive.maintain(now,true);
        assertFalse(archive.hasConsolidatedIdentity(expiredId));
        assertTrue(archive.hasConsolidatedIdentity(recentId));
        assertTrue(archive.pendingPvtCleanupOwners().contains(archive.archiveInstance()+"/identity/"+expiredId));
    }

    @Test public void staleQueueGenerationCannotRecreateClearedArchive() {
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host1","",now);
        long previous=IdentityArchive.generation();
        assertTrue(archive.clear());
        assertFalse(archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(sample)),previous));
        assertEquals(0,id(sample));
    }

    @Test public void sharedAccountConsolidatesLargeBatchesWithoutGraphLimits() {
        IdentityRecognition.Sample[] samples=new IdentityRecognition.Sample[128];
        for(int i=0;i<samples.length;i++)samples[i]=s("one","Nick"+i,"generic","host"+i,"sharedAccount",now+i);
        writeBatches(samples);
        long canonical=archive.canonicalConsolidatedIdentity(id(samples[0]));
        assertTrue(canonical>0);
        Set<Long> identities=new HashSet<>();
        for(IdentityRecognition.Sample sample:samples)identities.add(archive.canonicalConsolidatedIdentity(id(sample)));
        assertEquals(Collections.singleton(canonical),identities);
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(1,scalar(db,"SELECT count(*) FROM ie2_recognition_keys WHERE identity_id=? AND kind=1",
                    Long.toString(canonical)));
        }
    }

    @Test public void transitionsAreNotPersistedAsRecognitionKeys() {
        IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host-a",null,now,"session:1");
        IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Bob","uvwxyz","host-b",null,now,"session:1");
        archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,after,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation());
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(0,scalar(db,"SELECT count(*) FROM ie2_recognition_keys WHERE kind NOT IN(1,3,4,5,7,8,9)"));
            assertEquals(0,scalar(db,"SELECT count(*) FROM sqlite_master WHERE type='table' AND name='ie2_session_events'"));
        }
    }

    @Test public void former512NodeCeilingDoesNotLimitOneConsolidatedIdentity() {
        IdentityRecognition.Sample[] samples=new IdentityRecognition.Sample[520];
        for(int i=0;i<samples.length;i++)samples[i]=s("one","Nick"+i,"generic","host"+i,"sharedAccount",now+i);
        writeBatches(samples);
        long canonical=archive.canonicalConsolidatedIdentity(id(samples[0]));
        for(IdentityRecognition.Sample sample:samples)
            assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(sample)));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(1,scalar(db,"SELECT count(*) FROM ie2_identities WHERE id=?",Long.toString(canonical)));
        }
    }

    @Test public void repeatedNickTransitionsKeepOneIdentityAndExpireOldNickEvidence() {
        String nick="Peer0";long at=now;String session="session:long-run";
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                nick,"abcdef","host",null,at,session);
        write(first);long canonical=archive.canonicalConsolidatedIdentity(id(first));
        for(int i=1;i<=40;i++) {
            String next="Peer"+i;
            IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    nick,"abcdef","host",null,at+i*DAY,session);
            IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    next,"abcdef","host",null,at+i*DAY,session);
            archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,after,
                    IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation());
            nick=next;
        }
        IdentityRecognition.Sample last=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                nick,"abcdef","host",null,at+40*DAY,session);
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(last)));
        archive.maintain(now+41*DAY,true);
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(0,scalar(db,"SELECT count(*) FROM ie2_recognition_keys k JOIN ie2_atoms n ON n.id=k.p2 "
                    +"WHERE k.identity_id=? AND k.kind=3 AND n.value='peer0'",Long.toString(canonical)));
            assertTrue(scalar(db,"SELECT count(*) FROM ie2_recognition_keys k JOIN ie2_atoms n ON n.id=k.p2 "
                    +"WHERE k.identity_id=? AND k.kind=3 AND n.value='peer40'",Long.toString(canonical))>0);
        }
    }

    @Test public void oneObservedTupleCanBridgeIdentitiesButNoSyntheticTupleIsCreated() {
        IdentityRecognition.Sample a=s("one","Alice","identA","hostA",null,now);
        IdentityRecognition.Sample b=s("one","Bob","identA","hostB",null,now+1);
        write(a,b);
        long aId=archive.canonicalConsolidatedIdentity(id(a)),bId=archive.canonicalConsolidatedIdentity(id(b));
        assertNotEquals(aId,bId);
        IdentityRecognition.Sample bridge=s("one","Alice","identA","hostB",null,now+2);
        write(bridge);
        long merged=archive.canonicalConsolidatedIdentity(id(bridge));
        assertEquals(merged,archive.canonicalConsolidatedIdentity(aId));
        assertEquals(merged,archive.canonicalConsolidatedIdentity(bId));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            Set<String> actual=new HashSet<>();
            try(Cursor c=db.rawQuery("SELECT kind,p1,p2,p3 FROM ie2_recognition_keys WHERE identity_id=?",
                    new String[]{Long.toString(merged)})) {
                while(c.moveToNext())actual.add(c.getInt(0)+":"+c.getLong(1)+":"+c.getLong(2)+":"+c.getLong(3));
            }
            assertEquals(4,actual.size());
        }
    }

    @Test public void asciiNormalizationAndCaseMappingStayInTheirKeyNamespaces() {
        IdentityRecognition.Sample rfcA=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "A[ice","AbCdEf","HOST","A[cct",now);
        IdentityRecognition.Sample rfcB=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "A{ICE","abcdef","host","a{CCT",now+1);
        IdentityRecognition.Sample ascii=new IdentityRecognition.Sample("one",IRCCaseMapping.ASCII,
                "A{ICE","otherIdent","other.host","A[cct",now+2);
        write(rfcA,rfcB,ascii);
        assertEquals(archive.canonicalConsolidatedIdentity(id(rfcA)),archive.canonicalConsolidatedIdentity(id(rfcB)));
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(rfcA)),archive.canonicalConsolidatedIdentity(id(ascii)));
    }

    @Test public void legacyGraphUpgradeExpectationsAreReplacedByIEv2NetworkIsolation() {
        // IEv2 cutover intentionally does not import historical nodes/events. A current observation is
        // resolved only from its own normalized keys and network; no legacy migration table is queried.
        IdentityRecognition.Sample first=s("one","Alice","abcdef","host","acct",now);
        IdentityRecognition.Sample other=s("two","Alice","abcdef","host","acct",now);
        write(first,other);
        assertTrue(id(first)>0&&id(other)>0);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(first)),archive.canonicalConsolidatedIdentity(id(other)));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(2,scalar(db,"SELECT count(*) FROM ie2_networks"));
            assertEquals(2,scalar(db,"SELECT count(DISTINCT identity_id) FROM ie2_recognition_keys"));
        }
    }

    @Test public void accountOnlyObservationIsPersistedWithoutFabricatedTechnicalIdentity() {
        IdentityRecognition.Sample account=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "","","","verifiedAccount",now);
        assertTrue(account.accountObservation());
        assertTrue(IdentityRecognition.keys(account).stream().allMatch(k->k.kind==IdentityRecognition.Kind.ACCOUNT));
        write(account);
        long identity=id(account);
        assertTrue(identity>0);
        assertEquals("verifiedaccount",archive.readConsolidatedIdentity(identity).value(IdentityArchiveV2Schema.VALUE_ACCOUNT));
        assertEquals("",archive.readConsolidatedIdentity(identity).value(IdentityArchiveV2Schema.VALUE_HOST));
    }

    @Test public void changingAccountAndNickKeepsHistoryUnderExplicitSessionTransitions() {
        long at=now;String scope="session:account-flow";
        IdentityRecognition.Sample start=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host",null,at,scope);
        IdentityRecognition.Sample account=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","firstAccount",at,scope);
        archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(start,account,
                IdentityRecognition.Kind.ACCOUNT_CHANGE)),IdentityArchive.generation());
        IdentityRecognition.Sample nickBefore=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Alice","abcdef","host","firstAccount",at+2,scope);
        IdentityRecognition.Sample nick=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Bob","newIdent","new.host","firstAccount",at+2,scope);
        archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(nickBefore,nick,
                IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation());
        assertEquals(archive.canonicalConsolidatedIdentity(id(start)),archive.canonicalConsolidatedIdentity(id(nick)));
        assertTrue(archive.consolidatedValues(id(nick)).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_NICK&&v.value.equals("alice")));
        assertTrue(archive.consolidatedValues(id(nick)).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_NICK&&v.value.equals("bob")));
        assertTrue(archive.consolidatedValues(id(nick)).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&v.value.equals("firstaccount")));
    }

    @Test public void fourNickAndAccountVariantsRemainOneConsolidatedIdentity() {
        String session="session:variants";long at=now;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Nick0","abcdef","host",null,at,session);
        write(first);long canonical=archive.canonicalConsolidatedIdentity(id(first));
        for(int i=1;i<=4;i++) {
            String next="Nick"+i;
            IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    "Nick"+(i-1),"abcdef","host",i==1?null:"acct"+(i-1),at+i,session);
            IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    next,"abcdef","host","acct"+i,at+i,session);
            IdentityRecognition.Kind transition=i==1?IdentityRecognition.Kind.ACCOUNT_CHANGE:IdentityRecognition.Kind.NICK_CHANGE;
            archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,after,transition)),
                    IdentityArchive.generation());
            assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(after)));
        }
        assertTrue(archive.consolidatedValues(canonical).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_NICK&&v.value.equals("nick4")));
    }

    @Test public void sameDistinctiveMaskAcrossSessionsResolvesOneIdentity() {
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Ugt","tw4nyzWpL","SimosNap-4n2nduretail.telecomitalia.it",null,now,"session:1");
        IdentityRecognition.Sample later=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Ugt","tw4nyzWpL","SimosNap-4n2nduretail.telecomitalia.it",null,now+1000,"session:2");
        write(first,later);
        assertEquals(archive.canonicalConsolidatedIdentity(id(first)),archive.canonicalConsolidatedIdentity(id(later)));
        IdentityRecognition.Sample otherNetwork=new IdentityRecognition.Sample("two",IRCCaseMapping.RFC1459,
                first.nick,first.ident,first.host,null,now+2000,"session:other");
        write(otherNetwork);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(first)),archive.canonicalConsolidatedIdentity(id(otherNetwork)));
    }

    @Test public void unknownAndKnownAccountSamplesShareOnlyObservedTechnicalIdentity() {
        IdentityRecognition.Sample unknown=s("one","Ferdinand25","3gLz94H6K","host",null,now-120000);
        IdentityRecognition.Sample known=s("one","Ferdinand25","3gLz94H6K","host","Ferdinand25",now);
        write(unknown,known);
        long canonical=archive.canonicalConsolidatedIdentity(id(unknown));
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(known)));
        assertTrue(archive.consolidatedValues(canonical).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&v.value.equals("ferdinand25")));
        IdentityRecognition.Sample sameNickDifferentTechnical=s("one","Ferdinand25","otherIdent","other.host",null,now+1);
        write(sameNickDifferentTechnical);
        assertNotEquals(canonical,archive.canonicalConsolidatedIdentity(id(sameNickDifferentTechnical)));
    }

    @Test public void lookupRefusesAmbiguousUnobservedEvidenceWithoutMerging() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host-a",null,now);
        IdentityRecognition.Sample b=s("one","Bob","abcdef","host-b",null,now+1);
        write(a,b);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(a)),archive.canonicalConsolidatedIdentity(id(b)));
        IdentityRecognition.Sample combined=s("one","Alice","abcdef","host-b",null,now+2);
        assertEquals(0,archive.findConsolidatedIdentity(combined,combined.at));
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(a)),archive.canonicalConsolidatedIdentity(id(b)));
    }

    @Test public void thousandObservationsAndNickChangesRemainOneIdentity() {
        String nick="Peer0",scope="session:message-load";long at=now;
        IdentityRecognition.Sample first=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,nick,
                "abcdef","host",null,at,scope);
        write(first);long canonical=archive.canonicalConsolidatedIdentity(id(first));
        for(int batch=0;batch<10;batch++) {
            List<IdentityRecognition.Event> events=new ArrayList<>();
            for(int i=0;i<100;i++)events.add(new IdentityRecognition.Event(new IdentityRecognition.Sample("one",
                    IRCCaseMapping.RFC1459,nick,"abcdef","host",i%2==0?null:"acct",++at,scope)));
            assertTrue(archive.recordRecognitionBatch(events,IdentityArchive.generation()));
        }
        for(int i=1;i<=20;i++) {
            String next="Peer"+i;
            IdentityRecognition.Sample before=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    nick,"abcdef","host",null,++at,scope);
            IdentityRecognition.Sample after=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                    next,"abcdef","host",null,at,scope);
            archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(before,after,
                    IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation());
            nick=next;
        }
        IdentityRecognition.Sample finalSample=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                nick,"abcdef","host","acct",at,scope);
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(finalSample)));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(1,scalar(db,"SELECT count(*) FROM ie2_identities WHERE id=?",Long.toString(canonical)));
            assertTrue(scalar(db,"SELECT count(*) FROM ie2_recognition_keys WHERE identity_id=?",Long.toString(canonical))>=22);
        }
    }

    @Test public void observedKeyTimestampRefreshDoesNotRewriteUnobservedKeys() {
        IdentityRecognition.Sample older=s("one","Alice","identA","hostA","accountA",now-20*DAY);
        IdentityRecognition.Sample current=s("one","Bob","identB","hostB","accountB",now);
        write(older,current);
        long olderId=id(older),currentId=id(current);
        assertNotEquals(archive.canonicalConsolidatedIdentity(olderId),archive.canonicalConsolidatedIdentity(currentId));
        IdentityRecognition.Sample refresh=s("one","Bob","identB","hostB","accountB",now+DAY);
        write(refresh);
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY);
            Cursor keys=db.rawQuery("SELECT k.last_seen,a.value FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 "
                    +"WHERE k.identity_id=? AND k.kind=3",new String[]{Long.toString(currentId)})) {
            assertTrue(keys.moveToFirst());
            do {assertEquals((now+DAY)/1000L,keys.getLong(0));} while(keys.moveToNext());
        }
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY);
            Cursor keys=db.rawQuery("SELECT max(last_seen) FROM ie2_recognition_keys WHERE identity_id=?",new String[]{Long.toString(olderId)})) {
            assertTrue(keys.moveToFirst());assertEquals(now/1000L-20*86400L,keys.getLong(0));
        }
    }

    @Test public void batchedKeyWritesPreserveAccountValuesWithoutLegacyBlocks() {
        IdentityRecognition.Sample anonymous=s(IdentityRecognition.SIMOSNAP,"Alice","abcdef","SimosNap-a.b.c.IP","*",now);
        IdentityRecognition.Sample known=s(IdentityRecognition.SIMOSNAP,"Alice","abcdef","SimosNap-a.b.c.IP","acct",now+1000);
        write(anonymous,known);
        long identity=archive.canonicalConsolidatedIdentity(id(known));
        assertTrue(archive.consolidatedValues(identity).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&v.value.equals("acct")&&v.lastSeen==(now+1000)/1000L));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY);
            Cursor columns=db.rawQuery("PRAGMA table_info(ie2_recognition_keys)",null)) {
            boolean blocked=false;
            while(columns.moveToNext())blocked|="blocked".equalsIgnoreCase(columns.getString(1));
            assertFalse("IEv2 has no graph exclusion/blacklist field",blocked);
            assertEquals(0,scalar(db,"SELECT count(*) FROM sqlite_master WHERE type='table' AND name='parameter_blocks'"));
        }
    }

    @Test public void compactKeysRetainExactPackingIncludingSupplementaryCharacters() {
        String[] parts={"RFC1459","Nick\uD83D\uDE00:[]","3:abc"};
        assertArrayEquals(parts,IdentityRecognition.unpack(IdentityRecognition.pack(parts),parts.length));
        IdentityRecognition.Sample a=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Nick\uD83D\uDE00[","abcdef","host1","account",now);
        IdentityRecognition.Sample b=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                "Nick\uD83D\uDE00]","abcdef","host2","other",now+1);
        assertNotEquals(archive.canonicalConsolidatedIdentity(archive.ensureConsolidatedObservation(a,IdentityArchive.generation())),
                archive.canonicalConsolidatedIdentity(archive.ensureConsolidatedObservation(b,IdentityArchive.generation())));
        IdentityRecognition.Key key=IdentityRecognition.keys(a).stream()
                .filter(k->k.kind==IdentityRecognition.Kind.NICK_IDENT).findFirst().get();
        assertEquals(3,IdentityRecognition.unpack(key.value(),3).length);
    }

    @Test public void stableAccountEvidenceAcrossChangingMasksExpiresByObservedKeys() {
        IdentityRecognition.Sample first=s("one","Alice","ident0","host0","AcCt",now);
        write(first);long canonical=archive.canonicalConsolidatedIdentity(id(first));
        for(int d=1;d<=35;d++)write(s("one","Nick"+d,"ident"+d,"host"+d,"ACCT",now+d*DAY));
        IdentityRecognition.Sample latest=s("one","Nick35","ident35","host35","acct",now+35*DAY);
        assertEquals(canonical,archive.canonicalConsolidatedIdentity(id(latest)));
        assertTrue(archive.consolidatedValues(canonical).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_ACCOUNT&&v.value.equals("acct")));
        archive.maintain(now+35*DAY,true);
        assertTrue(archive.hasConsolidatedIdentity(canonical));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(0,scalar(db,"SELECT count(*) FROM ie2_recognition_keys k JOIN ie2_atoms a ON a.id=k.p2 "
                    +"WHERE k.identity_id=? AND k.kind=3 AND a.value='alice'",Long.toString(canonical)));
        }
        assertTrue(archive.findConsolidatedIdentity(latest,latest.at)>0);
    }

    @Test public void accountNormalizationUsesNetworkAndCaseMappingNamespaces() {
        IdentityRecognition.Sample rfc=s("one","Alice","guest","localhost","A[cct",now);
        IdentityRecognition.Sample rfcFolded=s("one","Other","other","other.host","a{CCT",now+1);
        IdentityRecognition.Sample otherNetwork=s("two","Alice","guest","localhost","A[cct",now+2);
        IdentityRecognition.Sample ascii=new IdentityRecognition.Sample("one",IRCCaseMapping.ASCII,
                "Alice","otherIdent","other.host","A[cct",now+3);
        write(rfc,rfcFolded,otherNetwork,ascii);
        assertEquals(archive.canonicalConsolidatedIdentity(id(rfc)),archive.canonicalConsolidatedIdentity(id(rfcFolded)));
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(rfc)),archive.canonicalConsolidatedIdentity(id(otherNetwork)));
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(rfc)),archive.canonicalConsolidatedIdentity(id(ascii)));
        assertTrue(IdentityRecognition.keys(s("one","Guest123","guest","unknown",null,now)).isEmpty());
    }

    @Test public void privateOwnerDoesNotExtendIEv2EvidenceRetention() {
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host","acct",now);
        write(sample);
        long identity=archive.canonicalConsolidatedIdentity(id(sample));
        String owner=archive.archiveInstance()+"/identity/"+identity;
        assertNotNull(PrivateHistoryRouter.storedScope(archive,owner,now));

        archive.maintain(now+31*DAY,true);
        assertFalse(archive.hasConsolidatedIdentity(identity));
        assertTrue(archive.pendingPvtCleanupOwners().contains(owner));
    }

    @Test public void ambiguousLookupDoesNotCreateOrMergeIdentity() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host-a",null,now);
        IdentityRecognition.Sample b=s("one","Bob","abcdef","host-b",null,now+1);
        write(a,b);
        long aId=archive.canonicalConsolidatedIdentity(id(a)),bId=archive.canonicalConsolidatedIdentity(id(b));
        IdentityRecognition.Sample ambiguous=s("one","Alice","abcdef","host-b",null,now+2);
        assertEquals(0,archive.findConsolidatedIdentity(ambiguous,ambiguous.at));
        assertTrue(archive.hasConsolidatedIdentity(aId));assertTrue(archive.hasConsolidatedIdentity(bId));
        assertNotEquals(archive.canonicalConsolidatedIdentity(aId),archive.canonicalConsolidatedIdentity(bId));
    }

    @Test public void legacyArchiveTablesAreAbsentDuringNormalIe2Operations() {
        IdentityRecognition.Sample a=s("one","Alice","abcdef","host-a","acct-a",now);
        IdentityRecognition.Sample b=s("one","Alice","abcdef","host-b","acct-b",now+1);
        write(a,b);
        IdentityRecognition.Sample c=s("one","Bob","abcdef","host-b","acct-c",now+2);
        write(c);
        assertEquals(archive.canonicalConsolidatedIdentity(id(a)),archive.canonicalConsolidatedIdentity(id(c)));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READONLY)) {
            for(String table:new String[]{"observed_nodes","recognition_keys","identity_links","account_anchors",
                    "technical_masks","identity_aliases","parameter_blocks","ie2_legacy_owner_map"})
                assertEquals(table+" is absent after IEv2 cutover",0,
                        scalar(db,"SELECT count(*) FROM sqlite_master WHERE type='table' AND name=?",table));
        }
    }

    @Test public void transitionMergeFaultRollsBackKeysValuesJournalAndPvtCleanup() {
        IdentityRecognition.Sample before=s("one","Alice","identA","hostA","accountA",now);
        IdentityRecognition.Sample after=s("one","Bob","identB","hostB","accountB",now+1);
        write(before,after);
        long beforeId=archive.canonicalConsolidatedIdentity(id(before));
        long afterId=archive.canonicalConsolidatedIdentity(id(after));
        assertNotEquals(beforeId,afterId);
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TRIGGER fail_ie2_merge BEFORE INSERT ON ie2_merge_journal "
                    +"BEGIN SELECT RAISE(ABORT,'ie2 injected merge failure'); END");
        }
        IdentityRecognition.Sample transitionedBefore=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                before.nick,before.ident,before.host,before.account,now+2,"session:merge");
        IdentityRecognition.Sample transitionedAfter=new IdentityRecognition.Sample("one",IRCCaseMapping.RFC1459,
                after.nick,after.ident,after.host,after.account,now+2,"session:merge");
        try {
            archive.recordRecognitionBatch(Collections.singletonList(new IdentityRecognition.Event(transitionedBefore,
                    transitionedAfter,IdentityRecognition.Kind.NICK_CHANGE)),IdentityArchive.generation());
            fail("Injected merge fault must roll back both observations and the merge");
        } catch(SQLiteConstraintException expected) {
            assertTrue(expected.getMessage().contains("ie2 injected merge failure"));
        }
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("DROP TRIGGER fail_ie2_merge");
            assertEquals(0,scalar(db,"SELECT count(*) FROM ie2_merge_journal"));
            assertEquals(0,scalar(db,"SELECT count(*) FROM ie2_pending_pvt_cleanup"));
        }
        assertTrue(archive.hasConsolidatedIdentity(beforeId));assertTrue(archive.hasConsolidatedIdentity(afterId));
        assertNotEquals(archive.canonicalConsolidatedIdentity(beforeId),archive.canonicalConsolidatedIdentity(afterId));
        assertEquals(beforeId,id(before));assertEquals(afterId,id(after));
    }

    @Test public void cleanupFaultRollsBackExpiryAndSuccessfulRetryQueuesPvtOwners() {
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host","acct",now);
        write(sample);long identity=archive.canonicalConsolidatedIdentity(id(sample));
        String owner=archive.archiveInstance()+"/identity/"+identity;

        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TRIGGER fail_ie2_identity_delete BEFORE DELETE ON ie2_identities "
                    +"BEGIN SELECT RAISE(ABORT,'ie2 injected cleanup failure'); END");
        }
        try {archive.maintain(now+31*DAY,true);fail("cleanup fault must abort prune");}
        catch(android.database.sqlite.SQLiteException expected) {
            assertTrue(expected.getMessage().contains("ie2 injected cleanup failure"));
        }
        assertTrue(archive.hasConsolidatedIdentity(identity));
        assertFalse(archive.pendingPvtCleanupOwners().contains(owner));
        try(SQLiteDatabase db=openDb(SQLiteDatabase.OPEN_READWRITE)) {db.execSQL("DROP TRIGGER fail_ie2_identity_delete");}
        archive.maintain(now+31*DAY,true);
        assertFalse(archive.hasConsolidatedIdentity(identity));
        assertTrue(archive.pendingPvtCleanupOwners().contains(owner));
    }

    @Test public void noGenericNicknameIdentOrHostCreatesPermanentIdentity() {
        IdentityRecognition.Sample guest=s("one","Guest123","android","unknown",null,now);
        assertTrue(IdentityRecognition.keys(guest).isEmpty());
        assertEquals(0,archive.ensureConsolidatedObservation(guest,IdentityArchive.generation()));
        assertEquals(0,id(guest));
        IdentityRecognition.Sample genericNick=s("one","Guest123","abcdef","host",null,now);
        write(genericNick);
        assertTrue(id(genericNick)>0); // distinctive ident and host remain valid criteria
    }

    @Test public void realNameIsDescriptiveAndNeverJoinsIdentities() {
        IdentityRecognition.Sample a=s("one","Alice","identA","hostA",null,now).withRealname("Same Name");
        IdentityRecognition.Sample b=s("one","Bob","identB","hostB",null,now+1).withRealname("Same Name");
        write(a,b);
        assertNotEquals(archive.canonicalConsolidatedIdentity(id(a)),archive.canonicalConsolidatedIdentity(id(b)));
        assertTrue(IdentityRecognition.keys(a).stream().noneMatch(k->k.parts.toString().contains("Same Name")));
        assertTrue(archive.consolidatedValues(id(a)).stream().anyMatch(v->
                v.type==IdentityArchiveV2Schema.VALUE_REALNAME&&v.value.equals("Same Name")));
    }

    @Test public void pvtCleanupQueueIsTransactionalAndIdempotent() {
        IdentityRecognition.Sample sample=s("one","Alice","abcdef","host","acct",now);
        write(sample);long identity=archive.canonicalConsolidatedIdentity(id(sample));
        assertTrue(archive.removeConsolidatedValue(identity,IdentityArchiveV2Schema.VALUE_IDENT,"abcdef"));
        assertTrue(archive.removeConsolidatedValue(identity,IdentityArchiveV2Schema.VALUE_ACCOUNT,"acct"));
        Set<String> pending=archive.pendingPvtCleanupOwners();
        String owner=archive.archiveInstance()+"/identity/"+identity;
        assertTrue(pending.contains(owner));
        archive.completePvtCleanup(Collections.singleton(owner));
        assertFalse(archive.pendingPvtCleanupOwners().contains(owner));
        archive.completePvtCleanup(Collections.singleton(owner));
        assertFalse(archive.pendingPvtCleanupOwners().contains(owner));
    }
}
