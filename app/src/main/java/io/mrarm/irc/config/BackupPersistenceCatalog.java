package io.mrarm.irc.config;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Runtime view of the versioned persistence catalog used to partition preferences. */
final class BackupPersistenceCatalog {
    private static volatile BackupPersistenceCatalog cached;
    private final Map<String,String> exact = new LinkedHashMap<>();
    private final Map<String,String> prefixes = new LinkedHashMap<>();

    private BackupPersistenceCatalog(Context context) throws IOException {
        try (InputStream input = context.getAssets().open("backup-persistence.yml");
             InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            JsonArray items = root.getAsJsonArray("items");
            for (JsonElement element : items) {
                JsonObject item = element.getAsJsonObject();
                if (!item.has("category") || !"include".equals(item.get("restore_policy").getAsString())) continue;
                String category = item.get("category").getAsString();
                if (!io.mrarm.irc.util.BackupManifest.CATEGORIES.contains(category)) continue;
                String key = item.get("key").getAsString();
                if (key.contains("<")) {
                    int marker = key.indexOf('<');
                    String prefix = key.substring(0, marker);
                    if (!prefix.isEmpty()) prefixes.put(prefix, category);
                } else if (key.startsWith("ThemeAppearance dynamic")) {
                    prefixes.put("theme_appearance_", category);
                } else if (key.matches("operator_reason_[1-5]")) exact.put(key, category);
                else if (key.indexOf(' ') < 0 && key.indexOf('/') < 0 && !key.endsWith(":"))
                    exact.put(key, category);
            }
        } catch (RuntimeException error) {
            throw new IOException("Invalid backup persistence catalog", error);
        }
    }

    static BackupPersistenceCatalog get(Context context) throws IOException {
        BackupPersistenceCatalog value = cached;
        if (value != null) return value;
        synchronized (BackupPersistenceCatalog.class) {
            if (cached == null) cached = new BackupPersistenceCatalog(context.getApplicationContext());
            return cached;
        }
    }

    String category(String key) {
        String value = exact.get(key);
        if (value != null) return value;
        for (Map.Entry<String,String> family : prefixes.entrySet())
            if (key.startsWith(family.getKey())) return family.getValue();
        return null;
    }
}
