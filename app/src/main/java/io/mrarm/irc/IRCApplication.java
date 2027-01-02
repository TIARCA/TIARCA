package io.mrarm.irc;

import android.app.Activity;
import android.app.Application;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.mrarm.irc.config.InterfaceSettingsRefreshState;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.config.UiSettingChangeCallback;
import io.mrarm.irc.identity.IdentityArchiveSettings;
import io.mrarm.irc.util.AppLocaleManager;
import io.mrarm.irc.util.DiagnosticLog;
import io.mrarm.irc.util.theme.AppearancePresetManager;

public class IRCApplication extends Application implements Application.ActivityLifecycleCallbacks {

    private static final String PREF_V18_THEME_MIGRATED = "v18_theme_migrated";
    private static final String PREF_INTENTIONAL_EXIT = "intentional_exit";

    private List<Activity> mActivities = new ArrayList<>();
    private int visibleActivities;
    private static volatile boolean background;
    public static boolean isInBackground(){return background;}
    private List<PreExitCallback> mPreExitCallbacks = new ArrayList<>();
    private List<ExitCallback> mExitCallbacks = new ArrayList<>();
    private final Handler identityMaintenanceTimer=new Handler(Looper.getMainLooper());
    private final Runnable identityMaintenance=new Runnable() {
        @Override public void run() {
            if(!identityMaintenanceEnabled())return;
            if(io.mrarm.irc.identity.IdentityArchive.exists(IRCApplication.this))
                io.mrarm.irc.util.AppExecutors.IO.execute(IRCApplication.this::maintainIdentityArchive);
            identityMaintenanceTimer.postDelayed(this,3_600_000L);
        }
    };

    @Override
    public void onCreate() {
        final long startupStarted = android.os.SystemClock.elapsedRealtime();
        long identityCutoverMs = 0;
        long settingsInitMs = 0;
        long restoreRecoveryMs = 0;
        boolean restoreMarkerPresent = false;
        super.onCreate();
        // An isolated service does not share TIARCA's UID or data. Never run
        // normal application initialization (settings, files, notifications) there.
        if (android.os.Process.isIsolated())
            return;
        long phaseStarted = android.os.SystemClock.elapsedRealtime();
        try {
            io.mrarm.irc.identity.IdentityCutoverReset.run(this);
        } catch (java.io.IOException error) {
            // Do not open stores while the interrupted selective reset is incomplete.
            throw new IllegalStateException("Identity cutover reset could not complete", error);
        } finally {
            identityCutoverMs = android.os.SystemClock.elapsedRealtime() - phaseStarted;
        }
        phaseStarted = android.os.SystemClock.elapsedRealtime();
        SettingsHelper.getInstance(this);
        SettingsHelper.registerCallbacks(this);
        settingsInitMs = android.os.SystemClock.elapsedRealtime() - phaseStarted;
        phaseStarted = android.os.SystemClock.elapsedRealtime();
        restoreMarkerPresent = io.mrarm.irc.config.RestoreSafety.isIncomplete(this);
        try {
            io.mrarm.irc.config.BackupManager.recoverInterrupted(this);
        } catch (java.io.IOException error) {
            throw new IllegalStateException("Interrupted backup restore could not be recovered", error);
        } finally {
            restoreRecoveryMs = android.os.SystemClock.elapsedRealtime() - phaseStarted;
        }
        scheduleIdentityMaintenance();
        // Do not initialize a new archive or capture its singleton on a background
        // thread when there is no history to maintain.
        if (io.mrarm.irc.identity.IdentityArchive.exists(this)) {
            io.mrarm.irc.util.AppExecutors.IO.execute(this::maintainIdentityArchive);
        }
        DiagnosticLog.initialize(this);
        final long startupElapsed = android.os.SystemClock.elapsedRealtime() - startupStarted;
        final long identityCutoverElapsed = identityCutoverMs;
        final long settingsInitElapsed = settingsInitMs;
        final long restoreRecoveryElapsed = restoreRecoveryMs;
        final boolean hadRestoreMarker = restoreMarkerPresent;
        DiagnosticLog.i(this, "STARTUP", () -> "phase=application_init elapsed_ms=" +
                startupElapsed + " identity_cutover_ms=" + identityCutoverElapsed +
                " settings_init_ms=" + settingsInitElapsed + " restore_recovery_ms=" +
                restoreRecoveryElapsed + " restore_marker_present=" + hadRestoreMarker);
        installDiagnosticCrashHandler();
        DiagnosticLog.i(this, "APP", () -> "Application process started");
        clearSessionRestoreAfterIntentionalExit();
        AppLocaleManager.applyStoredLanguage(this);
        migrateDefaultThemeForV18();
        AppearancePresetManager.getInstance(this);
        NotificationManager.createDefaultChannels(this);
        DirectShareManager.initialize(this);
        registerActivityLifecycleCallbacks(this);
    }

    private boolean identityMaintenanceEnabled() {
        return IdentityArchiveSettings.sizeLimitMb(this)>0||IdentityArchiveSettings.expiryDays(this)>0;
    }

    @UiSettingChangeCallback(keys={io.mrarm.irc.identity.PrivateHistoryManager.RETENTION,
            io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_RETENTION,
            io.mrarm.irc.identity.PrivateHistoryManager.PRIVATE_LIMIT_MB,
            io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_LIMIT_MB})
    public void scheduleChatHistoryMaintenance() {
        if(!ServerConnectionManager.hasInstance())return;
        if(io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(this,false)>0
                ||io.mrarm.irc.identity.PrivateHistoryManager.retentionDays(this,true)>0
                ||io.mrarm.irc.identity.PrivateHistoryManager.sizeLimitMb(this,false)>0
                ||io.mrarm.irc.identity.PrivateHistoryManager.sizeLimitMb(this,true)>0)
            ChatLogStorageManager.getInstance(this);
    }

    @UiSettingChangeCallback(keys={IdentityArchiveSettings.SIZE_LIMIT_MB,IdentityArchiveSettings.EXPIRY_DAYS})
    private void scheduleIdentityMaintenance() {
        identityMaintenanceTimer.removeCallbacks(identityMaintenance);
        if(identityMaintenanceEnabled())identityMaintenanceTimer.postDelayed(identityMaintenance,3_600_000L);
    }

    private void maintainIdentityArchive() {
        try {
            io.mrarm.irc.identity.IdentityArchive archive=io.mrarm.irc.identity.IdentityArchive.get(this);
            archive.maintain(System.currentTimeMillis(),false);
        } catch(Exception e) {
            android.util.Log.w("IdentityArchive","Archive maintenance failed",e);
        }
    }

    private void installDiagnosticCrashHandler() {
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            String threadName = thread == null ? "unknown" : thread.getName();
            DiagnosticLog.e(this, "CRASH", () ->
                    "Uncaught exception thread=" + threadName, error);
            if (previous != null)
                previous.uncaughtException(thread, error);
        });
    }

    private void clearSessionRestoreAfterIntentionalExit() {
        SharedPreferences preferences = SettingsHelper.getPreferences();
        if (!preferences.getBoolean(PREF_INTENTIONAL_EXIT, false))
            return;
        DiagnosticLog.d(this, "APP", () ->
                "Clearing session restore state after intentional exit");
        clearConnectedServersFile();
        io.mrarm.irc.irc.AwayResumeState.clearAll(this);
        preferences.edit().remove(PREF_INTENTIONAL_EXIT).apply();
    }

    private void clearConnectedServersFile() {
        File connectedServers = new File(getFilesDir(),
                ServerConnectionManager.CONNECTED_SERVERS_FILE_PATH);
        if (connectedServers.exists()) {
            boolean deleted = connectedServers.delete();
            DiagnosticLog.d(this, "APP", () ->
                    "Connected-server recovery file deleted=" + deleted);
        }
    }

    private void migrateDefaultThemeForV18() {
        SharedPreferences preferences = SettingsHelper.getPreferences();
        if (preferences.getBoolean(PREF_V18_THEME_MIGRATED, false))
            return;
        String theme = preferences.getString("theme", null);
        SharedPreferences.Editor editor = preferences.edit();
        if (theme == null || "default".equals(theme) || "default_dark".equals(theme))
            editor.putString("theme", "default_dark");
        editor.putBoolean(PREF_V18_THEME_MIGRATED, true).apply();
        DiagnosticLog.d(this, "APP", () -> "Legacy default theme migration applied");
    }

    public void addPreExitCallback(PreExitCallback c) {
        mPreExitCallbacks.add(c);
    }

    public void removePreExitCallback(PreExitCallback c) {
        mPreExitCallbacks.remove(c);
    }

    public void addExitCallback(ExitCallback c) {
        mExitCallbacks.add(c);
    }

    public void removeExitCallback(ExitCallback c) {
        mExitCallbacks.remove(c);
    }

    public boolean requestExit() {
        for (PreExitCallback exitCallback : mPreExitCallbacks) {
            if (!exitCallback.onAppPreExit()) {
                DiagnosticLog.d(this, "APP", () -> "Explicit app exit vetoed by callback");
                return false;
            }
        }
        DiagnosticLog.i(this, "APP", () -> "Explicit app exit requested");
        SettingsHelper.getPreferences().edit().putBoolean(PREF_INTENTIONAL_EXIT, true).commit();
        io.mrarm.irc.irc.AwayResumeState.clearAll(this);
        for (ExitCallback exitCallback : mExitCallbacks)
            exitCallback.onAppExiting();
        for (Activity activity : mActivities)
            activity.finish();
        ServerConnectionManager.destroyInstance();
        IRCService.stop(this);
        // The connected-servers file is crash/session recovery state, not server configuration.
        // Clear it only for an explicit user exit so reopening TIARCA starts a fresh session.
        clearConnectedServersFile();
        return true;
    }


    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        mActivities.add(activity);
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " created restored=" +
                        (savedInstanceState != null));
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " destroyed changingConfigurations=" +
                        activity.isChangingConfigurations());
        mActivities.remove(activity);
    }

    @Override
    public void onActivityStarted(Activity activity) {
        visibleActivities++;background=false;
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " started");
    }

    @Override
    public void onActivityResumed(Activity activity) {
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " resumed");
        if (activity instanceof MainActivity) {
            // Interface settings are edited in a separate Activity while MainActivity remains
            // paused underneath it. Recreate only after the user has actually left the Interface
            // section and only when a relevant preference changed, so every already-instantiated
            // chat tab is rebound from the persisted settings in one pass.
            if (InterfaceSettingsRefreshState.consumeRefreshPending()) {
                MainActivity mainActivity = (MainActivity) activity;
                // Theme changes already schedule their own recreation in ThemedActivity.onStart().
                if (!mainActivity.hasThemeChanged()) {
                    DiagnosticLog.d(this, "LIFECYCLE", () ->
                            "MainActivity recreating after interface settings change");
                    mainActivity.recreate();
                }
                return;
            }
            UpdateManager.maybePromptAndCheck(activity);
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " paused");
    }

    @Override
    public void onActivityStopped(Activity activity) {
        visibleActivities=Math.max(0,visibleActivities-1);background=visibleActivities==0;
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " stopped");
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        DiagnosticLog.d(this, "LIFECYCLE", () ->
                activity.getClass().getSimpleName() + " saving instance state");
    }


    public interface PreExitCallback {
        boolean onAppPreExit();
    }


    public interface ExitCallback {
        void onAppExiting();
    }

}
