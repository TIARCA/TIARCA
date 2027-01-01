package io.mrarm.irc.config;

import android.content.Context;

import io.mrarm.irc.BuildConfig;
import io.mrarm.irc.util.DefaultPreferences;

/** Explicit, independent opt-ins for optional third-party services in the F-Droid build. */
public final class ExternalServiceConsent {
    public static final String YOUTUBE = "external_consent_youtube";
    public static final String TMDB = "external_consent_tmdb";
    public static final String SIMOSNAP_MEDIA = "external_consent_simosnap_media";
    public static final String SIMOSNAP_AVATARS = "external_consent_simosnap_avatars";

    private ExternalServiceConsent() { }

    public static boolean allowed(Context context, String preference) {
        return isAllowed(BuildConfig.FLAVOR.equals("fdroid"),
                DefaultPreferences.get(context).getBoolean(preference, false));
    }

    public static boolean isAllowed(boolean fdroidBuild, boolean explicitConsent) {
        return !fdroidBuild || explicitConsent;
    }
}
