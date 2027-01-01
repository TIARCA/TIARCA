package io.mrarm.irc.identity;

import io.mrarm.chatlib.irc.IRCCaseMapping;
import org.junit.Test;
import java.util.Set;
import java.util.HashSet;
import java.util.Arrays;
import static org.junit.Assert.*;
import static io.mrarm.irc.identity.IdentityRecognition.Kind.*;

public class IdentityRecognitionTest {
    private static IdentityRecognition.Sample sample(String nick,String ident,String host,String account) {
        return new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,IRCCaseMapping.RFC1459,
                nick,ident,host,account,1000);
    }
    private static Set<IdentityRecognition.Kind> kinds(IdentityRecognition.Sample sample) {
        Set<IdentityRecognition.Kind> result=new HashSet<>();
        for(IdentityRecognition.Key key:IdentityRecognition.keys(sample))result.add(key.kind);
        return result;
    }
    private static String key(IdentityRecognition.Sample sample, IdentityRecognition.Kind kind) {
        for(IdentityRecognition.Key k:IdentityRecognition.keys(sample))if(k.kind==kind)return k.value();
        return null;
    }
    @Test public void durableCriterionCodesAndAritiesRemainStable() {
        IdentityRecognition.Kind[] expected={ACCOUNT,NICK_CHANGE,NICK_IDENT,NICK_PROVIDER,NICK_IP1,
                HOST_IDENT,IDENT_PROVIDER,IDENT_IP1,ACCOUNT_CHANGE,CHGHOST};
        int[] codes={1,2,3,4,5,7,8,9,11,12};
        int[] arities={2,0,3,3,3,2,2,2,0,0};
        for(int i=0;i<expected.length;i++) {
            IdentityRecognition.Kind kind=expected[i];
            assertEquals(codes[i],kind.code);
            assertSame(kind,IdentityRecognition.Kind.fromCode(codes[i]));
            if(arities[i]>0)assertEquals(arities[i],kind.keyArity());
            else try {kind.keyArity();fail("Transition accepted as key");}
                catch(IllegalArgumentException expectedError) {}
        }
        for(int removed:new int[]{6,10})try {
            IdentityRecognition.Kind.fromCode(removed);
            fail("Removed recognition code accepted: "+removed);
        } catch(IllegalArgumentException expectedError) {}
    }

    @Test public void domainAndCloakCriteriaAreDistinct() {
        assertEquals(new HashSet<>(Arrays.asList(ACCOUNT,NICK_IDENT,NICK_PROVIDER,HOST_IDENT,IDENT_PROVIDER)),
                kinds(sample("Alice","abcdef","SimosNap-aaa.retail.telecomitalia.it","Account")));
        assertEquals(new HashSet<>(Arrays.asList(NICK_IDENT,NICK_IP1,HOST_IDENT,IDENT_IP1)),
                kinds(sample("Alice","abcdef","SimosNap-aaa.bbb.ccc.IP","*")));
        assertEquals(new HashSet<>(Arrays.asList(NICK_IDENT,HOST_IDENT)),
                kinds(sample("Alice","abcdef","ordinary.example.net","0")));
    }
    @Test public void neverMatchStandaloneGenericFields() {
        assertTrue(kinds(sample("Guest12","android","SimosNap-aaa.bbb.ccc.IP",null)).isEmpty());
        assertTrue(kinds(sample("Alice","guest","localhost",null)).isEmpty());
        assertFalse(kinds(sample("Alice","abcdef","SimosNap-a..ccc.IP",null)).contains(NICK_IP1));
        assertNull(key(sample("Alice","abcdef","SimosNap-a.b.c.IP",null),NICK_PROVIDER));
    }
    @Test public void providerAndIp1SuffixKeysFollowObservedLabels() {
        IdentityRecognition.Sample a=sample("Alice","abcdef","SimosNap-a.foo.example.co.uk",null);
        IdentityRecognition.Sample b=sample("Alice","abcdef","SimosNap-b.bar.example.co.uk",null);
        assertEquals(key(a,NICK_PROVIDER),key(b,NICK_PROVIDER));
        IdentityRecognition.Sample x=sample("Alice","abcdef","SimosNap-a.x.y.IP",null);
        IdentityRecognition.Sample y=sample("Alice","abcdef","SimosNap-b.z.y.IP",null);
        assertEquals(key(x,NICK_IP1),key(y,NICK_IP1));
        assertNotEquals(key(x,NICK_IP1),key(sample("Alice","abcdef","SimosNap-b.z.w.y.IP",null),NICK_IP1));
    }
    @Test public void longCloaksRequireTwoOrThreeMatchingSuffixLabels() {
        IdentityRecognition.Sample a=sample("Alice","abcdef","SimosNap-a.b.c.d.e.IP",null);
        IdentityRecognition.Sample b=sample("Alice","abcdef","SimosNap-x.y.z.q.e.IP",null);
        IdentityRecognition.Sample c=sample("Alice","abcdef","SimosNap-x.y.z.d.e.IP",null);
        IdentityRecognition.Sample d=sample("Alice","abcdef","SimosNap-x.y.c.d.e.IP",null);
        for(IdentityRecognition.Kind k:Arrays.asList(NICK_IP1,IDENT_IP1))
            assertNotEquals(key(a,k),key(b,k));
        for(IdentityRecognition.Kind k:Arrays.asList(NICK_IP1,IDENT_IP1)){
            assertEquals(key(a,k),key(c,k));
            assertEquals(key(a,k),key(d,k));
        }
        assertNotEquals(key(a,NICK_IP1),key(sample("Alice","abcdef","SimosNap-x.c.d.e.IP",null),NICK_IP1));
    }

    @Test public void caseMappingAndNetworkIsolation() {
        assertEquals(key(sample("A[ce","abcdef","host",null),NICK_IDENT),
                key(sample("a{ce","abcdef","host",null),NICK_IDENT));
        IdentityRecognition.Sample ascii=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,
                IRCCaseMapping.ASCII,"a{ce","abcdef","host",null,1000);
        assertNotEquals(key(ascii,NICK_IDENT),key(sample("a{ce","abcdef","host",null),NICK_IDENT));
        assertEquals(IdentityRecognition.SIMOSNAP,IdentityRecognition.network("SimosNap"));
        assertEquals(IdentityRecognition.network("IRCnet"),IdentityRecognition.network("ircNET"));
        assertNotEquals(IdentityRecognition.network("IRCnet"),IdentityRecognition.network("Undernet"));
        assertFalse(kinds(new IdentityRecognition.Sample("other",IRCCaseMapping.ASCII,
                "Alice","abcdef","SimosNap-a.b.c.IP",null,1000)).contains(NICK_IP1));
    }
    @Test public void accountWithoutCompleteMaskIsMetadataOnly() {
        IdentityRecognition.Sample a=sample("Alice",null,null,"acct");
        assertFalse(a.valid());
        assertTrue(a.accountObservation());
        assertEquals(new HashSet<>(Arrays.asList(ACCOUNT)),kinds(a));
        assertFalse(sample("Alice","abcdef",null,"acct").valid());
        assertTrue(sample("Alice","abcdef","host",null).valid());
    }
    @Test public void exactRawMaskIsStableEvenWithoutRecognitionKeys() {
        assertEquals(sample("Guest1","guest","localhost",null).tuple(),
                sample("Guest1","guest","localhost",null).tuple());
    }

    @Test public void malformedCloaksNeverProduceProviderOrIpKeys() {
        for(String host:Arrays.asList("SimosNap-.b.c.IP","SimosNap-a..c.IP",
                "SimosNap-a.b.c.IP.","SimosNap-a_.b.c.IP","SimosNap-a.b.c!net.it")) {
            assertEquals(new HashSet<>(Arrays.asList(NICK_IDENT,HOST_IDENT)),
                    kinds(sample("Alice","abcdef",host,null)));
        }
        assertTrue(kinds(sample("Guest12","android","SimosNap-a.b.c.IP",null)).isEmpty());
        assertTrue(kinds(sample("GuestX","abcdef","SimosNap-a.b.c.IP",null)).contains(NICK_IP1));
    }

    @Test public void typedKeyPartsKeepTheDurablePackedRepresentation() {
        IdentityRecognition.Sample observation=sample("A[ce","abcdef","SimosNap-a.b.c.IP","Account");
        for(IdentityRecognition.Key k:IdentityRecognition.keys(observation)) {
            assertEquals(k.kind.keyArity(),k.parts.length);
            assertArrayEquals(k.parts,IdentityRecognition.unpack(k.value(),k.kind.keyArity()));
        }
        assertEquals(IdentityRecognition.pack("RFC1459","a{ce","abcdef"),
                key(observation,NICK_IDENT));
        assertEquals("a{b|~}",IRCCaseMapping.RFC1459.fold("A[B\\^]"));
        assertEquals("a[b\\^]",IRCCaseMapping.ASCII.fold("A[B\\^]"));
        assertEquals("a{b|^}",IRCCaseMapping.STRICT_RFC1459.fold("A[B\\^]"));
    }

    @Test public void approvedGenericNickAndIdentFiltersAreIndependent() {
        assertEquals(new HashSet<>(Arrays.asList(HOST_IDENT)),
                kinds(sample("Nickname42","goodident","host.example",null)));
        assertTrue(kinds(sample("Kiwi","android","host.example",null)).isEmpty());
        assertTrue(kinds(sample("Alice","~android","host.example",null)).isEmpty());
        assertTrue(kinds(sample("Guest123","goodident","SimosNap-a.b.c.IP",null)).contains(HOST_IDENT));
        assertTrue(kinds(sample("Pincopalli","goodident","SimosNap-a.b.c.IP",null)).contains(HOST_IDENT));
        assertEquals(key(sample("Guest123","goodident","SimosNap-a.b.c.IP",null),HOST_IDENT),
                key(sample("Pincopalli","goodident","SimosNap-a.b.c.IP",null),HOST_IDENT));
        assertTrue(kinds(sample("Guest123","guest","SimosNap-a.b.c.IP","account")).contains(ACCOUNT));
        assertFalse(kinds(sample("Guest123","guest","SimosNap-a.b.c.IP",null)).contains(NICK_IP1));
    }

    @Test public void accountAloneIsSufficientAndCodesSixAndTenAreNotGenerated() {
        IdentityRecognition.Sample account=new IdentityRecognition.Sample(IdentityRecognition.SIMOSNAP,
                IRCCaseMapping.RFC1459,null,null,null,"Account",1000);
        assertEquals(new HashSet<>(Arrays.asList(ACCOUNT)),kinds(account));
        Set<IdentityRecognition.Kind> generated=kinds(sample("Alice","abcdef","SimosNap-a.b.c.IP",null));
        assertTrue(generated.contains(NICK_IP1));
        assertTrue(generated.contains(IDENT_IP1));
    }
}
