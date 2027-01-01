package io.mrarm.irc.setting.fragment;

import io.mrarm.irc.R;
import io.mrarm.irc.config.ExternalServiceConsent;
import io.mrarm.irc.setting.CheckBoxSetting;
import io.mrarm.irc.setting.SettingsListAdapter;
import io.mrarm.irc.util.DefaultPreferences;

/** Independent opt-ins for optional network integrations in the F-Droid build. */
public final class ExternalServicesSettingsFragment extends SettingsListFragment
        implements NamedSettingsFragment {
    @Override public String getName() { return getString(R.string.external_services_title); }

    @Override public SettingsListAdapter createAdapter() {
        SettingsListAdapter adapter = new SettingsListAdapter(this);
        android.content.SharedPreferences prefs = DefaultPreferences.get(requireActivity());
        adapter.add(new CheckBoxSetting(getString(R.string.external_consent_youtube),
                getString(R.string.external_consent_youtube_desc), false)
                .linkPreference(prefs, ExternalServiceConsent.YOUTUBE));
        adapter.add(new CheckBoxSetting(getString(R.string.external_consent_tmdb),
                getString(R.string.external_consent_tmdb_desc), false)
                .linkPreference(prefs, ExternalServiceConsent.TMDB));
        adapter.add(new CheckBoxSetting(getString(R.string.external_consent_media),
                getString(R.string.external_consent_media_desc), false)
                .linkPreference(prefs, ExternalServiceConsent.SIMOSNAP_MEDIA));
        adapter.add(new CheckBoxSetting(getString(R.string.external_consent_avatars),
                getString(R.string.external_consent_avatars_desc), false)
                .linkPreference(prefs, ExternalServiceConsent.SIMOSNAP_AVATARS));
        return adapter;
    }
}
