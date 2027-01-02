package io.mrarm.irc.lua;

import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class LuaStorageQuotaTest {
    @Test public void countsUtf8BytesNotCharacters() throws Exception {
        String full = "é".repeat(4096);
        assertEquals(8192, LuaStorageQuota.encodeValue(full).length);
        assertNull(LuaStorageQuota.encodeValue(full + "a"));
        assertNull(LuaStorageQuota.encodeValue("bad\0value"));
        assertFalse(LuaStorageQuota.validKey("é"));
        assertEquals(Collections.singletonMap("a", full),
                LuaStorageQuota.apply(Collections.emptyMap(), Arrays.asList("store", "a", full)));
    }

    @Test public void enforcesIntermediateQuotaEvenIfLaterEraseWouldFit() throws Exception {
        Map<String, String> before = new LinkedHashMap<>();
        for (int i = 0; i < 15; i++) before.put("k" + i, "x".repeat(8192));
        LuaStorageQuota.checkTotal(before);
        try {
            LuaStorageQuota.apply(before, Arrays.asList("store", "new", "x".repeat(8192),
                    "erase", "k0", "1"));
            fail("Intermediate overflow accepted");
        } catch (IOException expected) {
            assertEquals("Lua storage quota exceeded", expected.getMessage());
        }
        assertEquals(15, before.size());
        Map<String, String> next = LuaStorageQuota.apply(before, Arrays.asList("erase", "k0", "1",
                "store", "new", "x".repeat(8192)));
        assertFalse(next.containsKey("k0"));
        assertEquals(15, next.size());
        LuaStorageQuota.checkTotal(next);
    }

    @Test public void replacingAndErasingTrackSizeAndOrder() throws Exception {
        Map<String, String> before = new LinkedHashMap<>();
        for (int i = 0; i < 32; i++) before.put("k" + i, "v");
        try {
            LuaStorageQuota.apply(before, Arrays.asList("store", "new", "v", "erase", "k0", "1"));
            fail("Intermediate key overflow accepted");
        } catch (IOException expected) {
            assertEquals("Too many Lua storage keys", expected.getMessage());
        }
        Map<String, String> next = LuaStorageQuota.apply(before, Arrays.asList("store", "k0", "longer",
                "erase", "missing", "1", "erase", "k1", "1", "store", "new", "v"));
        assertEquals("longer", next.get("k0"));
        assertEquals("v", before.get("k0"));
        assertEquals(32, next.size());
        assertEquals("new", new java.util.ArrayList<>(next.keySet()).get(31));
    }

    @Test public void sharedEditorTracksNoopReplacementAndErase() throws Exception {
        LuaStorageQuota.Editor editor=new LuaStorageQuota.Editor(java.util.Collections.emptyMap());
        int bytes=LuaStorageQuota.mutationBytes("store","k","é");
        assertEquals(3,bytes);
        assertTrue(editor.change("k","é",bytes));
        assertFalse(editor.change("k","é",bytes));
        assertTrue(editor.change("k","1",LuaStorageQuota.mutationBytes("erase","k","1")));
        assertFalse(editor.change("k","1",0));
        assertTrue(editor.values.isEmpty());
    }
}
