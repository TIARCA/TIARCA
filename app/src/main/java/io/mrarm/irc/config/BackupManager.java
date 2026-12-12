package io.mrarm.irc.config;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import io.mrarm.irc.util.DefaultPreferences;
import android.util.Log;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.exception.ZipException;
import net.lingala.zip4j.model.FileHeader;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionLevel;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringWriter;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.lua.LuaScriptStore;
import io.mrarm.irc.lua.LuaScriptDispatcher;
import io.mrarm.irc.setting.ListWithCustomSetting;
import io.mrarm.irc.util.theme.ThemeInfo;
import io.mrarm.irc.util.theme.ThemeManager;
import io.mrarm.irc.util.theme.UserPresetStore;

public class BackupManager {

    private static final String BACKUP_PREFERENCES_PATH = "preferences.json";
    private static final String BACKUP_PREF_VALUES_PREFIX = "pref_values/";
    private static final String BACKUP_SERVER_PREFIX = "servers/server-";
    private static final String BACKUP_SERVER_SUFFIX = ".json";
    private static final String BACKUP_SERVER_CERTS_PREFIX = "servers/server-certs-";
    private static final String BACKUP_SERVER_CERTS_SUFFIX = ".jks";
    private static final String BACKUP_NOTIFICATION_RULES_PATH = "notification_rules.json";
    private static final String BACKUP_COMMAND_ALIASES_PATH = "command_aliases.json";
    private static final String NOTIFICATION_COUNT_DB_PATH = "notification-count.db";
    private static final String BACKUP_THEME_PREFIX = "themes/theme-";
    private static final String BACKUP_THEME_SUFFIX = ".json";
    private static final String BACKUP_USER_PRESETS_PATH = "user_presets.json";

    public static void createBackup(Context context, File file, String password) throws IOException {
        try (ZipFile zipFile = new ZipFile(file,
                password == null ? null : password.toCharArray())) {
            Log.d("BackupManager", "createBackup: " + file.getAbsolutePath());
            ZipParameters params = new ZipParameters();
            params.setCompressionMethod(CompressionMethod.DEFLATE);
            params.setCompressionLevel(CompressionLevel.NORMAL);
            if (password != null) {
                params.setEncryptFiles(true);
                params.setEncryptionMethod(EncryptionMethod.AES);
                params.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
            }

            params.setFileNameInZip(BACKUP_PREFERENCES_PATH);
            zipFile.addStream(exportPreferencesToJson(context), params);

            for (File f : SettingsHelper.getInstance(context).getCustomFiles()) {
                params.setFileNameInZip(BACKUP_PREF_VALUES_PREFIX + f.getName());
                zipFile.addFile(f, params);
            }

            StringWriter writer;

            ServerConfigManager configManager = ServerConfigManager.getInstance(context);
            for (ServerConfigData data : configManager.getServers()) {
                writer = new StringWriter();
                SettingsHelper.getGson().toJson(data, writer);
                params.setFileNameInZip(BACKUP_SERVER_PREFIX + data.uuid + BACKUP_SERVER_SUFFIX);
                zipFile.addStream(new ByteArrayInputStream(writer.toString().getBytes()), params);
                File sslCertsFile = configManager.getServerSSLCertsFile(data.uuid);
                if (sslCertsFile.exists()) {
                    synchronized (ServerCertificateManager.get(sslCertsFile)) { // lock the helper to prevent any writes to the file
                        params.setFileNameInZip(BACKUP_SERVER_CERTS_PREFIX + data.uuid + BACKUP_SERVER_CERTS_SUFFIX);
                        zipFile.addFile(sslCertsFile, params);
                    }
                }
            }

            writer = new StringWriter();
            NotificationRuleManager.saveUserRuleSettings(context, writer);
            params.setFileNameInZip(BACKUP_NOTIFICATION_RULES_PATH);
            zipFile.addStream(new ByteArrayInputStream(writer.toString().getBytes()), params);

            writer = new StringWriter();
            CommandAliasManager.getInstance(context).saveUserSettings(writer);
            params.setFileNameInZip(BACKUP_COMMAND_ALIASES_PATH);
            zipFile.addStream(new ByteArrayInputStream(writer.toString().getBytes()), params);

            NotificationCountStorage countStorage = NotificationCountStorage.getInstance(context);
            countStorage.open();
            countStorage.close();
            File countDbFile = NotificationCountStorage.getFile(context);
            if (countDbFile.exists()) {
                params.setFileNameInZip(NOTIFICATION_COUNT_DB_PATH);
                zipFile.addFile(countDbFile, params);
            }
            countStorage.open();

            ThemeManager themeManager = ThemeManager.getInstance(context);
            for (ThemeInfo themeInfo : themeManager.getCustomThemes()) {
                params.setFileNameInZip(BACKUP_THEME_PREFIX + themeInfo.uuid + BACKUP_THEME_SUFFIX);
                zipFile.addFile(themeManager.getThemePath(themeInfo.uuid), params);
            }

            params.setFileNameInZip(BACKUP_USER_PRESETS_PATH);
            String[] importedPresetIds = UserPresetStore.snapshotMarkedPresetIds(context)
                    .toArray(new String[0]);
            zipFile.addStream(new ByteArrayInputStream(
                    SettingsHelper.getGson().toJson(importedPresetIds).getBytes()), params);
            // User-imported Lua sources are backed up, but activation and
            // send permissions are ALWAYS excluded and must be granted again.
            LuaScriptStore.get(context).exportToBackup(zipFile, params);
        } catch (ZipException e) {
            throw new IOException(e);
        }
    }

    public static boolean verifyBackupFile(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            FileHeader preferences = zipFile.getFileHeader(BACKUP_PREFERENCES_PATH);
            FileHeader notificationRules = zipFile.getFileHeader(BACKUP_NOTIFICATION_RULES_PATH);
            FileHeader commandAliases = zipFile.getFileHeader(BACKUP_COMMAND_ALIASES_PATH);
            return preferences != null && notificationRules != null && commandAliases != null;
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    public static boolean isBackupPasswordProtected(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            FileHeader preferences = zipFile.getFileHeader(BACKUP_PREFERENCES_PATH);
            return preferences != null && preferences.isEncrypted();
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    public static void restoreBackup(Context context, File file, String password) throws IOException {
        try (ZipFile zipFile = new ZipFile(file,
                password == null ? null : password.toCharArray())) {

            Reader reader = new BufferedReader(new InputStreamReader(zipFile.getInputStream(
                    zipFile.getFileHeader(BACKUP_PREFERENCES_PATH))));
            importPreferencesFromJson(context, reader);
            reader.close();
            List<UUID> removeLogServers = new ArrayList<>();
            ServerConnectionManager.getInstance(context).disconnectAndRemoveAllConnections(true);
            // The archive is local-only. Stop old connections before clearing
            // the derived history and invalidating their queued observations.
            if (!io.mrarm.irc.identity.IdentityArchive.get(context).clear())
                throw new IOException("Unable to clear local identity archive");
            for (ServerConfigData server : ServerConfigManager.getInstance(context).getServers())
                removeLogServers.add(server.uuid);
            ServerConfigManager.getInstance(context).deleteAllServers(false);

            ThemeManager themeManager = ThemeManager.getInstance(context);
            File themeDir = themeManager.getThemesDir();
            File[] themeDirFiles = themeDir.listFiles();
            if (themeDirFiles != null) {
                for (File f : themeDirFiles)
                    f.delete();
            }
            themeDir.mkdir();

            // The imported-preset registry lives outside DefaultPreferences. Clear it before
            // restoring so legacy backups cannot inherit stale flags from the current install.
            UserPresetStore.replaceMarkedPresetIds(context, java.util.Collections.emptySet());

            for (Object header : zipFile.getFileHeaders()) {
                if (!(header instanceof FileHeader))
                    continue;
                FileHeader fileHeader = (FileHeader) header;
                if (fileHeader.getFileName().startsWith(BACKUP_SERVER_PREFIX) &&
                        fileHeader.getFileName().endsWith(BACKUP_SERVER_SUFFIX)) {
                    reader = new BufferedReader(new InputStreamReader(zipFile.getInputStream(
                            fileHeader)));
                    ServerConfigData data = SettingsHelper.getGson().fromJson(reader,
                            ServerConfigData.class);
                    data.migrateLegacyProperties(ChatSettings.shouldHideJoinPartMessages());
                    reader.close();
                    ServerConfigManager.getInstance(context).saveServer(data);
                    removeLogServers.remove(data.uuid);
                }
                if (fileHeader.getFileName().startsWith(BACKUP_SERVER_CERTS_PREFIX) &&
                        fileHeader.getFileName().endsWith(BACKUP_SERVER_CERTS_SUFFIX)) {
                    String uuid = fileHeader.getFileName();
                    uuid = uuid.substring(BACKUP_SERVER_CERTS_PREFIX.length(), uuid.length() -
                            BACKUP_SERVER_CERTS_SUFFIX.length());
                    ServerCertificateManager helper = ServerCertificateManager.get(context,
                            UUID.fromString(uuid));
                    try {
                        helper.loadKeyStore(zipFile.getInputStream(fileHeader));
                        helper.saveKeyStore();
                    } catch (GeneralSecurityException exception) {
                        throw new IOException(exception);
                    }
                }
                if (fileHeader.getFileName().startsWith(BACKUP_PREF_VALUES_PREFIX)) {
                    String name = fileHeader.getFileName();
                    int iof = name.lastIndexOf('/');
                    if (iof != -1)
                        name = name.substring(iof + 1);
                    zipFile.extractFile(fileHeader,
                            ListWithCustomSetting.getCustomFilesDir(context).getAbsolutePath(),
                            name);
                }
                if (fileHeader.getFileName().startsWith(BACKUP_THEME_PREFIX) &&
                        fileHeader.getFileName().endsWith(BACKUP_THEME_SUFFIX)) {
                    String uuid = fileHeader.getFileName();
                    uuid = uuid.substring(BACKUP_THEME_PREFIX.length(), uuid.length() -
                            BACKUP_THEME_SUFFIX.length());
                    try {
                        File extractTo = themeManager.getThemePath(UUID.fromString(uuid));
                        zipFile.extractFile(fileHeader, extractTo.getParentFile().getAbsolutePath(),
                                extractTo.getName());
                    } catch (IllegalArgumentException e) {
                        Log.w("BackupManager", "Failed to restore theme " + uuid);
                    }
                }
                if (BACKUP_USER_PRESETS_PATH.equals(fileHeader.getFileName())) {
                    reader = new BufferedReader(new InputStreamReader(zipFile.getInputStream(
                            fileHeader)));
                    String[] ids = SettingsHelper.getGson().fromJson(reader, String[].class);
                    reader.close();
                    UserPresetStore.replaceMarkedPresetIds(context, ids == null ?
                            java.util.Collections.emptySet() : java.util.Arrays.asList(ids));
                }
            }

            for (UUID uuid : removeLogServers) {
                File f = ServerConfigManager.getInstance(context).getServerChatLogDir(uuid);
                File[] files = f.listFiles();
                if (files != null) {
                    for (File ff : files)
                        ff.delete();
                    f.delete();
                }
            }

            reader = new BufferedReader(new InputStreamReader(zipFile.getInputStream(
                    zipFile.getFileHeader(BACKUP_NOTIFICATION_RULES_PATH))));
            NotificationRuleManager.loadUserRuleSettings(reader);
            reader.close();
            NotificationRuleManager.saveUserRuleSettings(context);

            reader = new BufferedReader(new InputStreamReader(zipFile.getInputStream(
                    zipFile.getFileHeader(BACKUP_COMMAND_ALIASES_PATH))));
            CommandAliasManager aliasManager = CommandAliasManager.getInstance(context);
            aliasManager.loadUserSettings(reader);
            reader.close();
            aliasManager.saveUserSettings();

            NotificationCountStorage.getInstance(context).close();
            SettingsHelper.deleteSQLiteDatabase(NotificationCountStorage.getFile(context));
            try {
                File countDbFile = NotificationCountStorage.getFile(context);
                zipFile.extractFile(NOTIFICATION_COUNT_DB_PATH,
                        countDbFile.getParentFile().getAbsolutePath(), countDbFile.getName());
            } catch (ZipException ignored) {
            }
            NotificationCountStorage.getInstance(context).open();

            // Validate all restored Lua sources/hash and keep them DISABLED.
            // Missing Lua entries in older backups clear the current script list.
            LuaScriptStore.get(context).restoreFromBackup(zipFile);
            LuaScriptDispatcher.get(context).reload();

            themeManager.reloadThemes();
        } catch (ZipException e) {
            throw new IOException(e);
        }
    }

    private static InputStream exportPreferencesToJson(Context context) {
        SharedPreferences prefs = DefaultPreferences.get(context);
        Map<String,Object> values=new HashMap<>(prefs.getAll());
        values.keySet().removeIf(k->k.startsWith(io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX)
                ||k.startsWith(io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX));
        String str = SettingsHelper.getGson().toJson(values);
        return new ByteArrayInputStream(str.getBytes());
    }

    @SuppressLint("ApplySharedPref")
    private static void importPreferencesFromJson(Context context, Reader reader) {
        SettingsHelper.getInstance(context).clear();
        SharedPreferences current = DefaultPreferences.get(context);
        SharedPreferences.Editor prefs = current.edit();
        // These references are local to the history/identity store and must not
        // survive a restore, even if they are absent from the incoming backup.
        for (String key : current.getAll().keySet()) {
            if (key.startsWith(io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX)
                    || key.startsWith(io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX))
                prefs.remove(key);
        }
        JsonObject obj = SettingsHelper.getGson().fromJson(reader, JsonObject.class);
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if(entry.getKey().startsWith(io.mrarm.irc.identity.PrivateHistoryManager.PROTECTED_PREFIX)
                    ||entry.getKey().startsWith(io.mrarm.irc.identity.PrivateHistoryManager.CHANNEL_PROTECTED_PREFIX))continue;
            JsonElement el = entry.getValue();
            if (el.isJsonArray()) {
                Set<String> items = new HashSet<>();
                for (JsonElement child : el.getAsJsonArray())
                    items.add(child.getAsString());
                prefs.putStringSet(entry.getKey(), items);
            } else {
                JsonPrimitive primitive = el.getAsJsonPrimitive();
                if (primitive.isBoolean()) {
                    prefs.putBoolean(entry.getKey(), primitive.getAsBoolean());
                } else if (primitive.isNumber()) {
                    Number number = primitive.getAsNumber();
                    if (number instanceof Float || number instanceof Double)
                        prefs.putFloat(entry.getKey(), number.floatValue());
                    else if (number instanceof Long)
                        prefs.putLong(entry.getKey(), number.longValue());
                    else
                        prefs.putInt(entry.getKey(), number.intValue());
                } else if (primitive.isString()) {
                    prefs.putString(entry.getKey(), primitive.getAsString());
                }
            }
        }
        prefs.commit(); // This will be called asynchronously
    }

}
