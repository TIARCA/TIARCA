package io.mrarm.irc.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Versioned metadata and plaintext integrity catalog for portable backup ZIPs. */
public final class BackupManifest {
    public static final String PATH = "tiarca-manifest.json";
    public static final int FORMAT_VERSION = 1;
    public static final Set<String> CATEGORIES = new LinkedHashSet<>(Arrays.asList(
            "interface", "servers", "identity", "pvt", "public", "automation", "general"));
    private static final Map<String, Set<String>> DEPENDENCIES = new LinkedHashMap<>();
    static {
        DEPENDENCIES.put("interface", new LinkedHashSet<>());
        DEPENDENCIES.put("servers", new LinkedHashSet<>());
        DEPENDENCIES.put("identity", new LinkedHashSet<>());
        DEPENDENCIES.put("pvt", new LinkedHashSet<>(Arrays.asList("servers", "identity")));
        DEPENDENCIES.put("public", new LinkedHashSet<>(Arrays.asList("servers")));
        DEPENDENCIES.put("automation", new LinkedHashSet<>(Arrays.asList("servers")));
        DEPENDENCIES.put("general", new LinkedHashSet<>());
    }

    private final JsonObject root;
    private BackupManifest(JsonObject root) { this.root = root; }

    static BackupManifest create(String appVersion, Map<String, JsonObject> entries,
                                 Set<String> explicitlyPresent) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", FORMAT_VERSION);
        root.addProperty("application_version", appVersion);
        JsonObject categories = new JsonObject();
        for (String id : CATEGORIES) {
            JsonObject category = new JsonObject();
            category.addProperty("present", explicitlyPresent.contains(id));
            JsonArray deps = new JsonArray();
            for (String dependency : DEPENDENCIES.get(id)) deps.add(dependency);
            category.add("dependencies", deps);
            categories.add(id, category);
        }
        root.add("categories", categories);
        JsonObject payloads = new JsonObject();
        for (Map.Entry<String, JsonObject> entry : entries.entrySet()) payloads.add(entry.getKey(), entry.getValue());
        root.add("payloads", payloads);
        return new BackupManifest(root);
    }

    byte[] encode() { return root.toString().getBytes(StandardCharsets.UTF_8); }

    public static BackupManifest parse(byte[] bytes) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) throw new IOException("Invalid backup manifest");
            JsonObject root = parsed.getAsJsonObject();
            if (!root.has("format_version") || root.get("format_version").getAsInt() != FORMAT_VERSION
                    || !root.has("application_version") || !root.has("categories") || !root.has("payloads"))
                throw new IOException("Unsupported backup manifest");
            JsonObject categories = root.getAsJsonObject("categories");
            if (!categories.keySet().equals(CATEGORIES)) throw new IOException("Invalid backup categories");
            Set<String> present = new LinkedHashSet<>();
            for (String id : CATEGORIES) {
                JsonObject category = categories.getAsJsonObject(id);
                if (category == null || !category.has("present") || !category.get("present").isJsonPrimitive()
                        || !category.get("present").getAsJsonPrimitive().isBoolean())
                    throw new IOException("Invalid category presence");
                JsonArray deps = category.getAsJsonArray("dependencies");
                if (deps == null || deps.size() != DEPENDENCIES.get(id).size())
                    throw new IOException("Invalid category dependencies");
                Set<String> actual = new LinkedHashSet<>();
                for (JsonElement value : deps) actual.add(value.getAsString());
                if (!actual.equals(DEPENDENCIES.get(id))) throw new IOException("Invalid category dependencies");
                if (category.get("present").getAsBoolean()) present.add(id);
            }
            for (String id : present)
                if (!present.containsAll(DEPENDENCIES.get(id))) throw new IOException("Backup category dependency missing");
            JsonObject payloads = root.getAsJsonObject("payloads");
            for (String name : payloads.keySet()) {
                if (PATH.equals(name) || name.startsWith("/") || name.contains(".."))
                    throw new IOException("Invalid backup payload path");
                JsonObject payload = payloads.getAsJsonObject(name);
                if (payload == null || !payload.has("category") || !CATEGORIES.contains(payload.get("category").getAsString())
                        || !present.contains(payload.get("category").getAsString())
                        || !payload.has("size") || payload.get("size").getAsLong() < 0
                        || !payload.has("sha256") || !payload.get("sha256").getAsString().matches("[0-9a-f]{64}"))
                    throw new IOException("Invalid backup payload metadata");
            }
            return new BackupManifest(root);
        } catch (RuntimeException error) {
            throw new IOException("Invalid backup manifest", error);
        }
    }

    public Set<String> payloadNames() { return root.getAsJsonObject("payloads").keySet(); }
    public String category(String name) { return root.getAsJsonObject("payloads").getAsJsonObject(name).get("category").getAsString(); }
    public long size(String name) { return root.getAsJsonObject("payloads").getAsJsonObject(name).get("size").getAsLong(); }
    public String sha256(String name) { return root.getAsJsonObject("payloads").getAsJsonObject(name).get("sha256").getAsString(); }
    public boolean present(String category) { return root.getAsJsonObject("categories").getAsJsonObject(category).get("present").getAsBoolean(); }

    public static Set<String> normalizeSelection(Set<String> requested, Set<String> available) {
        Set<String> result = new LinkedHashSet<>();
        if (requested != null) for (String id : requested)
            if (CATEGORIES.contains(id) && (available == null || available.contains(id))) result.add(id);
        boolean changed;
        do {
            changed = false;
            for (String id : new LinkedHashSet<>(result))
                if (!result.containsAll(DEPENDENCIES.get(id))) changed |= result.remove(id);
        } while (changed);
        return result;
    }

    public static Set<String> toggleSelection(Set<String> current, String id, boolean enabled,
                                              Set<String> available) {
        if (!CATEGORIES.contains(id) || (available != null && !available.contains(id)))
            return normalizeSelection(current, available);
        Set<String> result = normalizeSelection(current, available);
        if (enabled) {
            if (result.containsAll(DEPENDENCIES.get(id))) result.add(id);
        } else {
            result.remove(id);
        }
        return normalizeSelection(result, available);
    }
}
