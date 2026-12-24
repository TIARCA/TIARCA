package io.mrarm.irc.config;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import io.mrarm.irc.util.DefaultPreferences;

import com.google.gson.Gson;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.mrarm.irc.setting.ListWithCustomSetting;

public class SettingsHelper implements SharedPreferences.OnSharedPreferenceChangeListener {

    public static final String COMPACT_MODE_ALWAYS = "always";
    public static final String COMPACT_MODE_NEVER = "never";
    public static final String COMPACT_MODE_AUTO = "auto";

    public static final String SWIPE_DISABLED = "disabled";
    public static final String SWIPE_LEFT_TO_RIGHT = "left_to_right";
    public static final String SWIPE_RIGHT_TO_LEFT = "right_to_left";
    public static final String SWIPE_UP_TO_DOWN = "up_to_down";
    public static final String SWIPE_DOWN_TO_UP = "down_to_up";

    private static SettingsHelper mInstance;

    private static Gson mGson = new Gson();

    public static SettingsHelper getInstance(Context context) {
        if (mInstance == null || context!=null&&mInstance.mContext!=context.getApplicationContext()) {
            if(mInstance!=null)mInstance.mPreferences.unregisterOnSharedPreferenceChangeListener(mInstance);
            mInstance = new SettingsHelper(context.getApplicationContext());
        }
        return mInstance;
    }

    public static Gson getGson() {
        return mGson;
    }

    public static void deleteSQLiteDatabase(File path) {
        path.delete();
        new File(path.getParent(), path.getName() + "-journal").delete();
        new File(path.getParent(), path.getName() + "-shm").delete();
        new File(path.getParent(), path.getName() + "-wal").delete();
    }

    private Context mContext;
    private SharedPreferences mPreferences;

    private static final Map<String, List<SettingChangeCallback>> sListeners = new HashMap<>();

    public SettingsHelper(Context context) {
        mContext = context.getApplicationContext();
        mPreferences = DefaultPreferences.get(context);
        mPreferences.registerOnSharedPreferenceChangeListener(this);
    }

    public static SharedPreferences getPreferences() {
        return SettingsHelper.getInstance(null).mPreferences;
    }

    public static Context getContext() {
        return SettingsHelper.getInstance(null).mContext;
    }

    public List<File> getCustomFiles() {
        List<File> ret = new ArrayList<>();
        String font = mPreferences.getString(ChatSettings.PREF_FONT, "default");
        if (ListWithCustomSetting.isPrefCustomValue(font)) {
            File file = ListWithCustomSetting.getCustomFile(mContext, ChatSettings.PREF_FONT, font);
            if (file != null && file.isFile()) ret.add(file);
        }
        return ret;
    }

    public void clear() {
        for (File file : getCustomFiles())
            file.delete();
        mPreferences.edit().clear().commit();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        final List<SettingChangeCallback> snapshot;
        synchronized (sListeners) {
            List<SettingChangeCallback> listeners = sListeners.get(key);
            if (listeners == null) return;
            snapshot = new ArrayList<>(listeners);
        }
        for (SettingChangeCallback listener : snapshot)
            listener.onSettingChanged(key);
    }

    public static Object getDefaultValue(String key) {
        Object value = AppSettings.getDefaultValue(key);
        if (value == null) value = ChatSettings.getDefaultValue(key);
        if (value == null) value = EventDisplaySettings.getDefaultValue(key);
        if (value == null) value = AutomatedSenderSettings.getDefaultValue(key);
        return value;
    }

    /** The portable decoder uses the declared storage type, not the current device value. */
    static Class<?> preferenceType(String key) {
        Object value = getDefaultValue(key);
        if (value != null) return value.getClass();
        Class<?> appearance = io.mrarm.irc.util.theme.AppearancePresetManager.preferenceType(key);
        if (appearance != null) return appearance;
        for (QuickCommandSettings.Command command : QuickCommandSettings.Command.values()) {
            if (command.enabledKey.equals(key)) return Boolean.class;
            if (command.triggerKey.equals(key)) return String.class;
        }
        for (String reason : OperatorReasonSettings.PREF_KEYS)
            if (reason.equals(key)) return String.class;
        switch (key) {
            case IdentitySettings.PREF_AUTOMATIC_USERNAME:
            case QuickCommandSettings.PREF_TMDB_KEY: return String.class;
            case IdentitySettings.PREF_CUSTOM_USERNAME_ENABLED:
            case QuickCommandSettings.PREF_ENABLED:
            case InAppAlertSettings.PREF_ENABLED:
            case InAppAlertSettings.PREF_SOUND:
            case InAppAlertSettings.PREF_PRIVATE_MESSAGES:
            case InAppAlertSettings.PREF_MENTIONS:
            case SharingSettings.PREF_UPLOADS:
            case SharingSettings.PREF_PICK_IMAGE:
            case SharingSettings.PREF_TAKE_PHOTO:
            case SharingSettings.PREF_PICK_VIDEO:
            case SharingSettings.PREF_RECORD_VIDEO:
            case SharingSettings.PREF_PICK_AUDIO:
            case SharingSettings.PREF_RECORD_VOICE:
            case SharingSettings.PREF_OTHER_FILES:
            case SharingSettings.PREF_INTERNAL_VIEWER:
            case io.mrarm.irc.identity.IdentityArchiveSettings.ENABLED: return Boolean.class;
            case io.mrarm.irc.identity.IdentityArchiveSettings.RETENTION:
            case io.mrarm.irc.identity.IdentityArchiveSettings.SIZE_LIMIT_MB:
            case io.mrarm.irc.identity.IdentityArchiveSettings.EXPIRY_DAYS:
            case io.mrarm.irc.identity.PrivateHistoryManager.RETENTION:
            case io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_RETENTION:
            case io.mrarm.irc.identity.PrivateHistoryManager.PRIVATE_LIMIT_MB:
            case io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_LIMIT_MB: return Integer.class;
            default: return null;
        }
    }

    static long getLong(SharedPreferences prefs, String key, long def) {
        try {
            return prefs.getLong(key, def);
        } catch (Exception e) {
            return prefs.contains(key) ? prefs.getInt(key, 0) : def;
        }
    }

    public static ListenerHandle changeEvent() {
        return new ListenerHandle();
    }

    public interface SettingChangeCallback {
        void onSettingChanged(String name);
    }

    public static class ListenerHandle {

        private final Map<String, List<SettingChangeCallback>> mCallbacks = new HashMap<>();
        private volatile boolean cancelled; // Also invalidates queued annotated UI callbacks.

        private ListenerHandle() {
        }

        public ListenerHandle cancel() {
            synchronized (sListeners) {
                cancelled = true;
                for (Map.Entry<String, List<SettingChangeCallback>> e : mCallbacks.entrySet()) {
                    List<SettingChangeCallback> globalList = sListeners.get(e.getKey());
                    if (globalList == null)
                        continue;
                    globalList.removeAll(e.getValue());
                    if (globalList.isEmpty()) sListeners.remove(e.getKey());
                }
                mCallbacks.clear();
            }
            return this;
        }

        public ListenerHandle listen(String property, SettingChangeCallback cb) {
            synchronized (sListeners) {
                List<SettingChangeCallback> globalList = sListeners.get(property);
                if (globalList == null) {
                    globalList = new ArrayList<>();
                    sListeners.put(property, globalList);
                }
                // A registration belongs to this handle, not to another handle
                // that happens to use the same callback object.
                SettingChangeCallback registered = name -> cb.onSettingChanged(name);
                globalList.add(registered);
                mCallbacks.computeIfAbsent(property, ignored -> new ArrayList<>()).add(registered);
                cancelled = false;
            }
            return this;
        }

        public ListenerHandle listen(String property, Runnable cb) {
            listen(property, (c) -> cb.run());
            return this;
        }

        public ListenerHandle listen(String[] properties, SettingChangeCallback cb) {
            for (String property : properties)
                listen(property, cb);
            return this;
        }

        public ListenerHandle listen(String[] properties, Runnable cb) {
            listen(properties, (c) -> cb.run());
            return this;
        }
    }

    private static final HashMap<Class<?>, ClassCallbackInfo> sCallbacks = new HashMap<>();
    // Keep cancellation handles alive; their annotated callbacks hold only weak targets.
    private static final WeakHashMap<Object, ListenerHandle> sRegisteredListeners = new WeakHashMap<>();
    private static final Handler sUiHandler = new Handler(Looper.getMainLooper());

    private static synchronized ClassCallbackInfo resolveCallbacks(Class<?> c) {
        ClassCallbackInfo i = sCallbacks.get(c);
        if (i != null)
            return i;
        i = new ClassCallbackInfo();
        sCallbacks.put(c, i);
        for (Method m : c.getDeclaredMethods()) {
            m.setAccessible(true);
            io.mrarm.irc.config.SettingChangeCallback a =
                    m.getAnnotation(io.mrarm.irc.config.SettingChangeCallback.class);
            if (a != null)
                i.methods.add(new ClassCallbackInfo.MethodInfo(m, a.keys(), false));

            io.mrarm.irc.config.UiSettingChangeCallback a2 =
                    m.getAnnotation(io.mrarm.irc.config.UiSettingChangeCallback.class);
            if (a2 != null)
                i.methods.add(new ClassCallbackInfo.MethodInfo(m, a2.keys(), true));
        }
        return i;
    }

    public static synchronized void registerCallbacks(Object o) {
        if (sRegisteredListeners.containsKey(o))
            return;
        ClassCallbackInfo c = resolveCallbacks(o.getClass());
        ListenerHandle handle = changeEvent();
        for (ClassCallbackInfo.MethodInfo m : c.methods) {
            SettingChangeCallback cb = m.createCallback(o, handle);
            for (String k : m.keys)
                handle.listen(k, cb);
        }
        sRegisteredListeners.put(o, handle);
    }

    public static synchronized void unregisterCallbacks(Object o) {
        ListenerHandle handle = sRegisteredListeners.remove(o);
        if (handle != null) handle.cancel();
    }

    private static class ClassCallbackInfo {

        private static class MethodInfo {
            private Method method;
            private String[] keys;
            private boolean onUi;

            private MethodInfo(Method method, String[] keys, boolean onUi) {
                this.method = method;
                this.keys = keys;
                this.onUi = onUi;
            }

            private SettingChangeCallback createCallback(Object o, ListenerHandle handle) {
                WeakReference<Object> target = new WeakReference<>(o);
                SettingChangeCallback invoke = name -> {
                    if (handle.cancelled) return;
                    Object owner = target.get();
                    if (owner == null) {
                        handle.cancel();
                        return;
                    }
                    try {
                        if (method.getParameterTypes().length > 0)
                            method.invoke(owner, name);
                        else
                            method.invoke(owner);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                };
                if (!onUi) return invoke;
                return name -> {
                    if (handle.cancelled) return;
                    if (Looper.getMainLooper().getThread() == Thread.currentThread())
                        invoke.onSettingChanged(name);
                    else
                        sUiHandler.post(() -> invoke.onSettingChanged(name));
                };
            }
        }

        private List<MethodInfo> methods = new ArrayList<>();
    }
}
