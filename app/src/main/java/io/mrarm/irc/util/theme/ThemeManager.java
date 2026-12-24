package io.mrarm.irc.util.theme;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.loader.ResourcesLoader;
import android.content.res.loader.ResourcesProvider;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatDelegate;

import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.Log;

import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

import io.mrarm.irc.R;
import io.mrarm.irc.config.AppSettings;
import io.mrarm.irc.config.SettingsHelper;
import io.mrarm.irc.util.IRCColorUtils;
import io.mrarm.irc.util.DefaultPreferences;
import io.mrarm.thememonkey.Theme;

public class ThemeManager {

    private static final String FILENAME_PREFIX = "theme-";
    private static final String FILENAME_SUFFIX = ".json";

    private static final String PREF_THEME_CUSTOM_PREFIX = "custom:";

    private static ThemeManager instance;

    public static synchronized ThemeManager getInstance(Context context) {
        if(context!=null){
            Context app=context.getApplicationContext();
            if(instance==null||instance.context!=app){
                if(instance!=null)instance.close();
                instance=new ThemeManager(app);
            }
        }
        return instance;
    }


    private Context context;
    private File themesDir;
    private ThemeResInfo currentTheme;
    private ThemeInfo currentCustomTheme;
    private Theme currentCustomThemePatcher;
    private ResourcesLoader currentCustomThemeLoader;
    // Android 11+ keeps ResourcesLoader overlays attached to a Resources instance until they are
    // explicitly removed. Track the loader actually applied to each live Resources object so a
    // custom-dark -> light/base transition cannot leave stale white text resources behind.
    private final Map<Resources, ResourcesLoader> appliedCustomThemeLoaders = new WeakHashMap<>();
    private List<ThemeChangeListener> themeChangeListeners = new ArrayList<>();
    private BaseTheme fallbackTheme;
    private Map<String, BaseTheme> baseThemes = new HashMap<>();
    private List<BaseTheme> baseThemeList = new ArrayList<>();
    private Map<UUID, ThemeInfo> customThemes = new HashMap<>();
    private boolean mNeedsApplyIrcColors = true;
    private volatile boolean restoringAppearance;
    private long restoreGeneration;
    private SharedPreferences.OnSharedPreferenceChangeListener appearancePreferenceListener;
    private SettingsHelper.ListenerHandle themeListener;
    private void close(){
        DefaultPreferences.get(context).unregisterOnSharedPreferenceChangeListener(appearancePreferenceListener);
        themeListener.cancel();
    }

    public ThemeManager(Context context) {
        this.context = context.getApplicationContext();
        themesDir = new File(this.context.getFilesDir(), "themes");

        fallbackTheme = new BaseTheme("default", R.string.value_default,
                R.style.AppTheme, R.style.AppTheme_NoActionBar, R.style.AppTheme_IRCColors,
                false);
        addBaseTheme(fallbackTheme);
        addBaseTheme(new BaseTheme("default_dark", R.string.theme_default_dark,
                R.style.AppTheme, R.style.AppTheme_NoActionBar, R.style.AppTheme_IRCColors,
                true));
        addBaseTheme(new BaseTheme("soft_dark", R.string.appearance_preset_soft,
                R.style.AppTheme_Soft, R.style.AppTheme_Soft_NoActionBar,
                R.style.AppTheme_Soft_IRCColors, true));
        addBaseTheme(new BaseTheme("terminal_dark", R.string.theme_terminal,
                R.style.AppTheme_Terminal, R.style.AppTheme_Terminal_NoActionBar,
                R.style.AppTheme_Terminal_IRCColors, true));
        addBaseTheme(new BaseTheme("high_contrast_light", R.string.theme_high_contrast,
                R.style.AppTheme_HighContrast, R.style.AppTheme_HighContrast_NoActionBar,
                R.style.AppTheme_HighContrast_IRCColors, false));
        reloadThemes();

        appearancePreferenceListener = (prefs, key) -> {
            if (restoringAppearance || currentCustomTheme == null
                    || UserPresetStore.contains(context, currentCustomTheme)
                    || !(PREF_THEME_CUSTOM_PREFIX + currentCustomTheme.uuid).equals(AppSettings.getTheme())
                    || !ThemeAppearance.isVisualPreferenceKey(key)
                    || AppearancePresetManager.publishedChange(prefs,key))
                return;
            ThemeAppearance.capture(this.context, currentCustomTheme);
            try {
                saveTheme(currentCustomTheme);
            } catch (IOException e) {
                Log.w("ThemeManager", "Failed to sync visual theme settings", e);
            }
        };
        DefaultPreferences.get(this.context)
                .registerOnSharedPreferenceChangeListener(appearancePreferenceListener);

        themeListener=SettingsHelper.changeEvent().listen(AppSettings.PREF_THEME, () -> {
            if (!restoringAppearance) onThemeSettingChanged();
        });
    }

    /** Ignore preference notifications queued by backup replacement. */
    public synchronized void beginBackupRestore() {
        restoreGeneration++;
        restoringAppearance = true;
        AppearancePresetManager.beginPublication();
    }

    public synchronized void endBackupRestore() {
        long generation = restoreGeneration;
        AppearancePresetManager.endPublication(DefaultPreferences.get(context));
        restoringAppearance = false;
        Runnable finish = () -> {
            if (generation == restoreGeneration) onThemeSettingChanged();
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) finish.run();
        else new android.os.Handler(android.os.Looper.getMainLooper()).post(finish);
    }

    public File getThemesDir() {
        return themesDir;
    }

    private void addBaseTheme(BaseTheme theme) {
        baseThemeList.add(theme);
        baseThemes.put(theme.getId(), theme);
    }

    public void reloadThemes() {
        try {
            ThemeBackup.recoverPending(context, themesDir);
        } catch (IOException failure) {
            Log.w("ThemeManager", "Unable to recover previous preset directory", failure);
            // Do not migrate or publish a partially installed theme set.
            customThemes.clear();
            applyTheme(fallbackTheme);
            return;
        }
        File[] themes = themesDir.listFiles();
        if (currentCustomTheme != null)
            applyTheme(fallbackTheme);
        customThemes.clear();
        if (themes != null) {
            java.util.Set<String> loaded = new java.util.HashSet<>();
            for (File themeFile : themes) {
                String fileName = themeFile.getName();
                if (fileName.endsWith(FILENAME_SUFFIX + ".bak"))
                    fileName = fileName.substring(0, fileName.length() - 4);
                if (!loaded.add(fileName)) continue;
                if (fileName.startsWith(FILENAME_PREFIX) && fileName.endsWith(FILENAME_SUFFIX)) {
                    try {
                        UUID uuid = UUID.fromString(fileName.substring(FILENAME_PREFIX.length(),
                                fileName.length() - FILENAME_SUFFIX.length()));
                        loadTheme(getThemePath(uuid), uuid);
                    } catch (IOException | RuntimeException e) {
                        // Do not destroy user data on malformed JSON or a temporary I/O error.
                        Log.w("ThemeManager", "Failed to load theme: " + fileName, e);
                    }
                }
            }
        }
        // The selected base theme must be applied even when the custom theme directory does not
        // exist yet (the normal state of a fresh installation).
        onThemeSettingChanged();
    }

    private ThemeInfo loadTheme(File themeFile, UUID uuid) throws IOException {
        ThemeInfo theme;
        try (InputStream input = new AtomicFile(themeFile).openRead()) {
            theme = ThemeArchive.readMetadata(input);
        }
        theme.uuid = uuid;
        theme.baseThemeInfo = getBaseThemeOrFallback(theme.base);
        customThemes.put(uuid, theme);
        if (ThemePresetMigrator.migrate(context, theme)) {
            theme.baseThemeInfo = getBaseThemeOrFallback(theme.base);
            try {
                saveTheme(theme);
            } catch (IOException failure) {
                Log.w("ThemeManager", "Unable to persist migrated preset", failure);
            }
        }
        return theme;
    }

    public File getThemePath(UUID uuid) {
        return new File(themesDir, FILENAME_PREFIX + uuid + FILENAME_SUFFIX);
    }

    public void saveTheme(ThemeInfo theme) throws IOException {
        boolean created = theme.uuid == null;
        UUID uuid = created ? UUID.randomUUID() : theme.uuid;
        if (!themesDir.isDirectory() && !themesDir.mkdirs())
            throw new IOException("Unable to create preset directory");
        ThemeArchive.writeMetadata(new AtomicFile(getThemePath(uuid)), theme);
        // Only publish a new preset after its metadata is durable.
        if (created) {
            theme.uuid = uuid;
            customThemes.put(uuid, theme);
        }
    }

    public void exportTheme(ThemeInfo theme, OutputStream output) throws IOException {
        // Exporting live modifications must not overwrite an imported preset's snapshot.
        ThemeInfo snapshot = new ThemeInfo();
        snapshot.copyFrom(theme);
        snapshot.name = theme.name;
        ThemeAppearance.capture(context, snapshot);
        Map<String, InputStream> assets = ThemeAppearance.openAssetsForExport(context, snapshot);
        try {
            ThemeArchive.write(snapshot, assets, output);
        } finally {
            closeAssetStreams(assets);
        }
    }

    public ThemeInfo importTheme(InputStream input) throws IOException {
        return importTheme(input, null);
    }

    public ThemeInfo importTheme(InputStream input, String displayName) throws IOException {
        ThemeArchive.ImportedTheme imported = ThemeArchive.read(input);
        ThemeBackup.recoverPending(context, themesDir);
        ThemeInfo theme = imported.theme;
        String fileName = UserPresetStore.nameFromFile(displayName);
        if (fileName != null && (UserPresetStore.isLegacyThemeFile(displayName)
                || theme.name == null || theme.name.trim().isEmpty()))
            theme.name = fileName;
        ThemePresetMigrator.migrate(context, theme);
        theme.baseThemeInfo = getBaseThemeOrFallback(theme.base);
        // Reserve the new preset's identity before copying assets, without
        // publishing incomplete metadata or writing the same JSON twice.
        theme.uuid=UUID.randomUUID();
        try {
            ThemeAppearance.storeImportedAssets(context,theme,imported.assets);
            saveTheme(theme);
            if (!UserPresetStore.mark(context, theme))
                throw new IOException("Unable to register imported preset");
        } catch(IOException | RuntimeException failure) {
            UserPresetStore.unmark(context, theme);
            new AtomicFile(getThemePath(theme.uuid)).delete();
            ThemeAppearance.deleteAssets(context,theme);
            throw failure;
        }
        customThemes.put(theme.uuid,theme);
        setTheme(theme);
        return theme;
    }

    public void deleteTheme(ThemeInfo theme) {
        customThemes.remove(theme.uuid);
        UserPresetStore.unmark(context, theme);
        new AtomicFile(getThemePath(theme.uuid)).delete();
        ThemeAppearance.deleteAssets(context, theme);
        if (currentCustomTheme == theme)
            setTheme(fallbackTheme);
    }

    public Collection<BaseTheme> getBaseThemes() {
        return baseThemeList;
    }

    public BaseTheme getBaseThemeOrFallback(String name) {
        BaseTheme ret = baseThemes.get(name);
        if (ret == null)
            return fallbackTheme;
        return ret;
    }

    public Collection<ThemeInfo> getCustomThemes() {
        return customThemes.values();
    }

    public ThemeInfo getCustomTheme(UUID uuid) {
        return customThemes.get(uuid);
    }

    public BaseTheme getFallbackTheme() {
        return fallbackTheme;
    }

    public ThemeResInfo getCurrentTheme() {
        return currentTheme;
    }

    public ThemeInfo getCurrentCustomTheme() {
        return currentCustomTheme;
    }

    public void addThemeChangeListener(ThemeChangeListener listener) {
        themeChangeListeners.add(listener);
    }

    public void removeThemeChangeListener(ThemeChangeListener listener) {
        themeChangeListeners.remove(listener);
    }

    private void onThemeSettingChanged() {
        String theme = AppSettings.getTheme();
        if (theme != null && theme.startsWith(PREF_THEME_CUSTOM_PREFIX)) {
            try {
                UUID uuid = UUID.fromString(
                        theme.substring(PREF_THEME_CUSTOM_PREFIX.length()));
                applyTheme(customThemes.get(uuid));
            } catch (IllegalArgumentException ignored) {
                applyTheme(fallbackTheme);
            }
        } else {
            applyTheme(baseThemes.get(theme));
        }

        for (ThemeChangeListener listener : themeChangeListeners)
            listener.onThemeChanged();
    }

    private void applyTheme(BaseTheme theme) {
        currentTheme = theme;
        currentCustomTheme = null;
        currentCustomThemePatcher = null;
        currentCustomThemeLoader = null;
        if (theme == null)
            currentTheme = fallbackTheme;
        mNeedsApplyIrcColors = true;
    }

    private void applyTheme(ThemeInfo theme) {
        currentTheme = null;
        currentCustomTheme = theme;
        currentCustomThemePatcher = null;
        currentCustomThemeLoader = null;
        if (theme == null)
            currentTheme = fallbackTheme;
        mNeedsApplyIrcColors = true;
    }

    public void setTheme(BaseTheme theme) {
        AppSettings.setTheme(theme.getId());
    }

    public void setTheme(ThemeInfo theme) {
        if (theme == null)
            return;
        if (ThemePresetMigrator.migrate(context, theme)) {
            theme.baseThemeInfo = getBaseThemeOrFallback(theme.base);
            try {
                saveTheme(theme);
            } catch (IOException e) {
                Log.w("ThemeManager", "Failed to migrate legacy preset", e);
            }
        }
        ThemeAppearance.apply(context, theme, PREF_THEME_CUSTOM_PREFIX + theme.uuid);
        // Selection is synchronous even when preference notifications are queued.
        if (currentCustomTheme != theme) onThemeSettingChanged();
    }

    public void invalidateCurrentCustomTheme() {
        if (currentCustomTheme == null)
            return;
        currentTheme = null;
        currentCustomThemePatcher = null;
        currentCustomThemeLoader = null;
        mNeedsApplyIrcColors = true;
        for (ThemeChangeListener listener : themeChangeListeners)
            listener.onThemeChanged();
    }

    public void applyThemeToActivity(Activity activity) {
        if (currentCustomThemePatcher == null && currentCustomThemeLoader == null &&
                currentCustomTheme != null) {
            ThemeResourceFileBuilder.CustomTheme theme = ThemeResourceFileBuilder
                    .createTheme(context, currentCustomTheme);
            currentTheme = theme;
            File themeFile = ThemeResourceFileBuilder.createThemeZipFile(context,
                    theme.getResTable());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                currentCustomThemeLoader = Api30ThemeLoader.create(themeFile);
            } else {
                currentCustomThemePatcher = new Theme(context, themeFile.getAbsolutePath());
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Resources resources = activity.getResources();
            ResourcesLoader appliedLoader = appliedCustomThemeLoaders.get(resources);
            if (appliedLoader != null && appliedLoader != currentCustomThemeLoader) {
                Api30ThemeLoader.removeFrom(resources, appliedLoader);
                appliedCustomThemeLoaders.remove(resources);
                appliedLoader = null;
            }
            if (currentCustomThemeLoader != null && appliedLoader != currentCustomThemeLoader) {
                Api30ThemeLoader.addTo(resources, currentCustomThemeLoader);
                appliedCustomThemeLoaders.put(resources, currentCustomThemeLoader);
            }
        }
        ThemeResInfo currentBaseTheme = currentTheme;
        if (currentCustomTheme != null)
            currentBaseTheme = currentCustomTheme.baseThemeInfo;
        boolean isThemeDark = currentBaseTheme instanceof BaseTheme &&
                ((BaseTheme) currentBaseTheme).isDark;
        if (mNeedsApplyIrcColors) {
            Configuration c = new Configuration();
            c.setToDefaults();
            c.uiMode = Configuration.UI_MODE_TYPE_NORMAL;
            if (currentBaseTheme instanceof BaseTheme && ((BaseTheme) currentBaseTheme).isDark)
                c.uiMode |= Configuration.UI_MODE_NIGHT_YES;
            Resources r = currentCustomThemeLoader != null ? activity.getResources() :
                    createThemeResources(c);
            Resources.Theme t = r.newTheme();
            ThemeResInfo resInfo = currentTheme != null ? currentTheme : fallbackTheme;
            t.applyStyle(resInfo.getThemeResId(), true);
            IRCColorUtils.loadColors(t, resInfo.getIRCColorsResId());
            mNeedsApplyIrcColors = false;
        }
        if (currentCustomThemePatcher != null) {
            currentCustomThemePatcher.applyToActivity(activity);
        }
        if (isThemeDark)
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
        else
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
    }

    private Resources createThemeResources(Configuration configuration) {
        if (currentCustomThemePatcher == null)
            return context.createConfigurationContext(configuration).getResources();
        return createLegacyPatchedResources(configuration);
    }

    @SuppressWarnings("deprecation")
    private Resources createLegacyPatchedResources(Configuration configuration) {
        // ThemeMonkey supplies a custom AssetManager on Android 9/10. The public replacement
        // (ResourcesLoader) only exists on Android 11+, where TIARCA already uses it instead.
        return new Resources(currentCustomThemePatcher.getAssetManager(),
                new DisplayMetrics(), configuration);
    }

    /** Uses Android's public dynamic-resource API on Android 11 and newer. */
    @RequiresApi(Build.VERSION_CODES.R)
    private static class Api30ThemeLoader {

        static ResourcesLoader create(File themeFile) {
            try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(themeFile,
                    ParcelFileDescriptor.MODE_READ_ONLY)) {
                ResourcesProvider provider = ResourcesProvider.loadFromApk(descriptor);
                ResourcesLoader loader = new ResourcesLoader();
                loader.addProvider(provider);
                return loader;
            } catch (IOException e) {
                throw new IllegalStateException("Unable to load custom theme resources", e);
            }
        }

        static void addTo(Resources resources, ResourcesLoader loader) {
            resources.addLoaders(loader);
        }

        static void removeFrom(Resources resources, ResourcesLoader loader) {
            resources.removeLoaders(loader);
        }
    }

    public int getThemeIdToApply(int appThemeId) {
        if (currentTheme == null)
            return appThemeId;
        if (appThemeId == R.style.AppTheme_NoActionBar)
            return currentTheme.getThemeNoActionBarResId();
        else if (appThemeId == R.style.AppTheme)
            return currentTheme.getThemeResId();
        else
            return appThemeId;
    }

    private static void closeAssetStreams(Map<String, InputStream> assets) {
        if (assets == null)
            return;
        for (InputStream stream : assets.values()) {
            if (stream == null)
                continue;
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
    }


    public interface ThemeChangeListener {

        void onThemeChanged();

    }


    public static class ThemeResInfo {

        private int themeResId;
        private int themeNoActionBarResId;
        private int ircColorsResId;

        public ThemeResInfo(int themeResId, int themeNoActionBarResId, int ircColorsResId) {
            this.themeResId = themeResId;
            this.themeNoActionBarResId = themeNoActionBarResId;
            this.ircColorsResId = ircColorsResId;
        }

        public int getThemeResId() {
            return themeResId;
        }

        public int getThemeNoActionBarResId() {
            return themeNoActionBarResId;
        }

        public int getIRCColorsResId() {
            return ircColorsResId;
        }

    }


    public static class BaseTheme extends ThemeResInfo {

        private String id;
        private int nameResId;
        private boolean isDark;

        public BaseTheme(String id, int nameResId, int themeResId, int themeNoActionBarResId,
                         int ircColorsResId, boolean isDark) {
            super(themeResId, themeNoActionBarResId, ircColorsResId);
            this.id = id;
            this.nameResId = nameResId;
            this.isDark = isDark;
        }

        public boolean isDark() {
            return isDark;
        }

        public String getId() {
            return id;
        }

        public int getNameResId() {
            return nameResId;
        }

    }

}
