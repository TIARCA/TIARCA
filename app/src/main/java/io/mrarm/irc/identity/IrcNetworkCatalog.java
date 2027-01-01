package io.mrarm.irc.identity;

import android.content.Context;
import com.google.gson.Gson;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Reads the existing offline IRC server catalogue; it is not a second registry. */
public final class IrcNetworkCatalog {
    private static volatile Map<String,String> byProfileName;

    private IrcNetworkCatalog() {}

    public static String networkForProfile(Context context, String profileName) {
        String key = IdentityNetworkResolver.normalize(profileName);
        if (key.isEmpty()) return "";
        Map<String,String> catalog = byProfileName;
        if (catalog == null) {
            synchronized (IrcNetworkCatalog.class) {
                catalog = byProfileName;
                if (catalog == null) byProfileName = catalog = load(context.getApplicationContext());
            }
        }
        return catalog.getOrDefault(key, "");
    }

    private static Map<String,String> load(Context context) {
        try (InputStreamReader reader = new InputStreamReader(
                context.getAssets().open("network_catalog.json"), StandardCharsets.UTF_8)) {
            Catalog catalog = new Gson().fromJson(reader, Catalog.class);
            Map<String,String> result = new LinkedHashMap<>();
            if (catalog != null && catalog.networks != null) {
                for (Entry entry : catalog.networks) {
                    String name = IdentityNetworkResolver.normalize(entry.name);
                    String network = IdentityNetworkResolver.normalize(entry.network);
                    if (!name.isEmpty() && !network.isEmpty()) result.put(name, entry.network.trim());
                }
            }
            return Collections.unmodifiableMap(result);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to load IRC network catalog", e);
        }
    }

    private static final class Catalog { Entry[] networks; }
    private static final class Entry { String name; String network; }
}
