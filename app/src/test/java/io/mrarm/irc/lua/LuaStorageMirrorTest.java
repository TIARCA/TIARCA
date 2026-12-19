package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class LuaStorageMirrorTest {
    private static final String ID = "1f1a37a1-b5be-44ef-a47d-2ba9980985cb";
    @Test public void deltasRequireExactBaseAndPreserveUnchangedBytes() {
        LuaStorageMirror mirror=new LuaStorageMirror();
        byte[][] first=mirror.resolve(ID,1,true,Arrays.asList("a","old","b","keep","c","remove"));
        assertNotNull(first);
        assertNull(mirror.resolve(ID,3,true,Arrays.asList("a","new"),2));
        assertNull(mirror.resolve(ID,2,true,Arrays.asList("a","new","a","bad"),1));
        assertNull(mirror.resolve(ID,2,true,Arrays.asList("missing",null),1));
        assertNull(mirror.resolve(ID,2,false,Collections.emptyList(),1));
        first=mirror.resolve(ID,1,true,Arrays.asList("a","old","b","keep","c","remove"));
        byte[][] next=mirror.resolve(ID,2,true,Arrays.asList("c",null,"a","new","d","added"),1);
        assertNotNull(next);
        assertEquals(6,next.length);
        assertArrayEquals("new".getBytes(java.nio.charset.StandardCharsets.UTF_8),next[1]);
        assertSame(first[3],next[3]);
        assertArrayEquals("d".getBytes(java.nio.charset.StandardCharsets.UTF_8),next[4]);
        assertNull(mirror.resolve(ID,3,true,Arrays.asList("a",""),2));
        assertSame(next,mirror.resolve(ID,2,true,null));
        mirror.clear();
        assertNull(mirror.resolve(ID,3,true,Arrays.asList("a","newer"),2));
    }

    @Test public void senderOnlyUsesSmallerOrderedPatches() {
        java.util.LinkedHashMap<String,String> values=new java.util.LinkedHashMap<>();
        values.put("a","1");
        values.put("b","unchanged stable value sufficiently long to make a patch worthwhile");
        LuaScriptStorage.Snapshot first=new LuaScriptStorage.Snapshot(1,values);
        values.put("a","2");
        LuaScriptStorage.Snapshot second=new LuaScriptStorage.Snapshot(2,values);
        assertEquals(Arrays.asList("a","2"),second.deltaFrom(first));
        values.remove("a");values.put("a","3");
        assertNull(new LuaScriptStorage.Snapshot(3,values).deltaFrom(second));
        assertNull(second.deltaFrom(null));
        assertNull(first.deltaFrom(second));
    }

    @Test public void onlyConfirmedRevisionsAreReused() {
        LuaStorageMirror mirror = new LuaStorageMirror();
        assertNull(mirror.resolve(ID, 1, true, null));
        byte[][] first = mirror.resolve(ID, 1, true, Arrays.asList("count", "1"));
        assertNotNull(first);
        for (int i = 0; i < 1000; i++)
            assertSame(first, mirror.resolve(ID, 1, true, null));
        assertNull(mirror.resolve(ID, 1, true, Arrays.asList("count", "2")));
        assertNull(mirror.resolve(ID, 2, true, null));
        byte[][] second = mirror.resolve(ID, 2, true, Arrays.asList("count", "2"));
        assertNotSame(first, second);
        assertNull(mirror.resolve(ID, 1, true, Arrays.asList("count", "1")));
        assertNull(mirror.resolve(ID, 3, true, Arrays.asList("count", "1", "count", "2")));
        assertEquals(0, mirror.resolve(ID, -1, false, Collections.emptyList()).length);
        assertNull(mirror.resolve(ID, 2, true, null));
        assertNotNull(mirror.resolve(ID, 3, true, Arrays.asList("count", "3")));
        mirror.clear();
        assertNull(mirror.resolve(ID, 3, true, null));
    }
}
