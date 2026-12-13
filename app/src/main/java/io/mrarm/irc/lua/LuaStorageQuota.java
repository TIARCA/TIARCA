package io.mrarm.irc.lua;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Shared byte-level storage limits, independent of persistence or IPC. */
final class LuaStorageQuota {
    static final int MAX_KEYS = 32;
    static final int MAX_VALUE_BYTES = 8192;
    static final int MAX_TOTAL_BYTES = 128 * 1024;
    private static final Pattern KEY = Pattern.compile("[a-zA-Z0-9_.-]{1,48}");

    private LuaStorageQuota() { }

    static boolean validKey(String key) {
        return key != null && KEY.matcher(key).matches();
    }

    static byte[] encodeValue(String value) {
        if (value == null || value.isEmpty() || value.indexOf('\0') >= 0 ||
                value.length() > MAX_VALUE_BYTES) return null;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        return bytes.length <= MAX_VALUE_BYTES ? bytes : null;
    }

    private static int entryBytes(String key, String value) throws IOException {
        byte[] bytes = encodeValue(value);
        if (!validKey(key) || bytes == null) throw new IOException("Invalid Lua storage entry");
        return key.length() + bytes.length; // Valid keys contain only ASCII.
    }

    private static void checkLimits(int count, int total) throws IOException {
        if (count > MAX_KEYS) throw new IOException("Too many Lua storage keys");
        if (total > MAX_TOTAL_BYTES) throw new IOException("Lua storage quota exceeded");
    }

    static void checkTotal(Map<String, String> values) throws IOException {
        checkLimits(values.size(), 0);
        int total = 0;
        for (Map.Entry<String, String> entry : values.entrySet())
            total += entryBytes(entry.getKey(), entry.getValue());
        checkLimits(values.size(), total);
    }

    /** Account for each existing entry once, then only for changed entries.
     * Enforce quotas after every mutation, not just at the end of the batch. */
    static LinkedHashMap<String, String> apply(Map<String, String> before, List<String> actions)
            throws IOException {
        LinkedHashMap<String, String> values = new LinkedHashMap<>(before);
        Map<String, Integer> sizes = null;
        int total = 0;
        for (int i = 0; i < actions.size(); i += 3) {
            String op = actions.get(i), key = actions.get(i + 1), value = actions.get(i + 2);
            if (!"store".equals(op) && !"erase".equals(op)) continue;
            if (sizes == null) {
                // Events without storage mutations must not scan existing values.
                sizes = new HashMap<>();
                checkLimits(values.size(), 0);
                for (Map.Entry<String, String> entry : values.entrySet()) {
                    int size = entryBytes(entry.getKey(), entry.getValue());
                    sizes.put(entry.getKey(), size);
                    total += size;
                }
                checkLimits(values.size(), total);
            }
            if (!validKey(key)) throw new IOException("Invalid Lua storage key");
            if ("store".equals(op)) {
                byte[] bytes = encodeValue(value);
                if (bytes == null) throw new IOException("Invalid Lua storage value");
                int size = key.length() + bytes.length;
                Integer old = sizes.put(key, size);
                total += size - (old == null ? 0 : old);
                values.put(key, value);
            } else {
                if (!"1".equals(value)) throw new IOException("Invalid Lua erase value");
                Integer old = sizes.remove(key);
                if (old != null) total -= old;
                values.remove(key);
            }
            checkLimits(values.size(), total);
        }
        return values;
    }
}
