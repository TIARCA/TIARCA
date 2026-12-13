package io.mrarm.irc.identity;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class IdentityComponentCacheTest {
    private static IdentityArchive.ComponentEntry entry(long from,long until,Long... ids) {
        return new IdentityArchive.ComponentEntry(Collections.unmodifiableList(Arrays.asList(ids)),from,until);
    }

    @Test public void pressureEvictsWholeLeastRecentlyUsedComponentOnly() {
        IdentityArchive.ComponentCache cache=new IdentityArchive.ComponentCache(5);
        IdentityArchive.ComponentEntry a=entry(10,100,1L,2L),b=entry(10,100,3L,4L),c=entry(10,100,5L,6L);
        cache.put(a);cache.put(b);
        assertSame(a,cache.get(2L,20));
        cache.put(c);
        assertNull(cache.get(3L,20));assertNull(cache.get(4L,20));
        assertSame(a,cache.get(1L,20));assertSame(c,cache.get(6L,20));
        cache.put(entry(10,100,10L,11L,12L,13L,14L,15L));
        assertSame(a,cache.get(2L,20));
    }

    @Test public void expiryAndOverlappingQueriesRemoveEveryOldAlias() {
        IdentityArchive.ComponentCache cache=new IdentityArchive.ComponentCache(10);
        IdentityArchive.ComponentEntry a=entry(10,20,1L,2L,3L);
        cache.put(a);
        assertSame(a,cache.get(3L,20));
        assertNull(cache.get(2L,21));assertNull(cache.get(1L,15));
        cache.put(a);
        assertNull(cache.get(1L,9));assertNull(cache.get(3L,15));
        cache.put(a);
        IdentityArchive.ComponentEntry b=entry(5,15,2L,4L);
        cache.put(b);
        assertNull(cache.get(1L,12));assertNull(cache.get(3L,12));
        assertSame(b,cache.get(2L,12));assertSame(b,cache.get(4L,12));
        cache.clear();assertNull(cache.get(4L,12));
    }
}
