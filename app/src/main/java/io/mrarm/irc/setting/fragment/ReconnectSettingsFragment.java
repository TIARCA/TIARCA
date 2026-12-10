package io.mrarm.irc.setting.fragment;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import io.mrarm.irc.util.DefaultPreferences;

import io.mrarm.irc.IRCService;
import io.mrarm.irc.R;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.setting.CheckBoxSetting;
import io.mrarm.irc.setting.ClickableSetting;
import io.mrarm.irc.setting.IntervalSetting;
import io.mrarm.irc.setting.ReconnectIntervalSetting;
import io.mrarm.irc.setting.SettingsListAdapter;

public class ReconnectSettingsFragment extends SettingsListFragment
        implements NamedSettingsFragment {

    private ClickableSetting mBatterySetting;

    @Override
    public String getName() {
        return getString(R.string.pref_header_reconnect);
    }

    @Override
    public SettingsListAdapter createAdapter() {
        SettingsListAdapter a = new SettingsListAdapter(this);
        SharedPreferences prefs = DefaultPreferences.get(getActivity());
        CheckBoxSetting mainSetting = new CheckBoxSetting(
                getString(R.string.pref_title_auto_reconnect),
                getString(R.string.pref_description_auto_reconnect));
        mainSetting.linkSetting(prefs, AppSettings.PREF_RECONNECT_ENABLED);
        a.add(mainSetting);
        a.add(new CheckBoxSetting(getString(R.string.pref_title_reconnect_connchg),
                getString(R.string.pref_description_reconnect_connchg))
                .linkSetting(prefs, AppSettings.PREF_RECONNECT_ON_CONNECTIVITY_CHANGE_ENABLED)
                .requires(mainSetting));
        a.add(new CheckBoxSetting(getString(R.string.pref_title_reconnect_wifi),
                getString(R.string.pref_description_reconnect_wifi))
                .linkSetting(prefs, AppSettings.PREF_RECONNECT_WI_FI_ONLY)
                .requires(mainSetting));
        a.add(new ReconnectIntervalSetting(getString(R.string.pref_title_reconnect_pattern))
                .linkPreference(prefs, AppSettings.PREF_RECONNECT_INTERVAL)
                .requires(mainSetting));
        CheckBoxSetting pingSetting = new CheckBoxSetting(getString(R.string.pref_title_ping_enabled),
                getString(R.string.pref_description_ping_enabled));
        pingSetting.linkSetting(prefs, AppSettings.PREF_PING_ENABLED);
        a.add(pingSetting);
        a.add(new CheckBoxSetting(getString(R.string.pref_title_ping_wifi),
                getString(R.string.pref_description_ping_wifi), true)
                .linkSetting(prefs, AppSettings.PREF_PING_WI_FI_ONLY)
                .requires(pingSetting));
        a.add(new IntervalSetting(getString(R.string.pref_title_ping_interval))
                .setMinDuration(15 * 60 * 1000)
                .linkSetting(prefs, AppSettings.PREF_PING_INTERVAL)
                .requires(pingSetting));
        CheckBoxSetting bootSetting = new CheckBoxSetting(
                getString(R.string.pref_title_start_on_boot),
                getString(R.string.pref_description_start_on_boot));
        bootSetting.setChecked(isStartOnBootEnabled());
        bootSetting.addListener((e) -> setStartOnBootEnabled(bootSetting.isChecked()));
        a.add(bootSetting);
        mBatterySetting = new ClickableSetting(getString(R.string.pref_title_battery_optimization),
                batteryDescription());
        mBatterySetting.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (ActivityNotFoundException e) {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + requireContext().getPackageName())));
            }
        });
        a.add(mBatterySetting);
        return a;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mBatterySetting != null)
            mBatterySetting.setDescription(batteryDescription());
    }

    private String batteryDescription() {
        PowerManager manager = requireContext().getSystemService(PowerManager.class);
        if (manager == null)
            return getString(R.string.pref_battery_status_unknown);
        return getString(manager.isIgnoringBatteryOptimizations(requireContext().getPackageName())
                ? R.string.pref_battery_exempt : R.string.pref_battery_restricted);
    }

    private boolean isStartOnBootEnabled() {
        return getContext().getPackageManager().getComponentEnabledSetting(
                new ComponentName(getContext(), IRCService.BootReceiver.class))
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private void setStartOnBootEnabled(boolean enabled) {
        getContext().getPackageManager().setComponentEnabledSetting(
                new ComponentName(getContext(), IRCService.BootReceiver.class),
                enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED :
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }

}
