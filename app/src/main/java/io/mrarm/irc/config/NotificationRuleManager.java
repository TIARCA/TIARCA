package io.mrarm.irc.config;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import android.util.AtomicFile;
import android.util.Log;
import java.util.concurrent.CopyOnWriteArrayList;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

import io.mrarm.irc.R;

public class NotificationRuleManager {

    public static final String RULES_PATH = "notification_rules.json";

    public static NotificationRule sNickMentionRule;
    public static NotificationRule sDirectMessageRule;
    public static NotificationRule sDirectNoticeRule;
    public static NotificationRule sChannelNoticeRule;
    public static NotificationRule sZNCPlaybackRule;
    static List<NotificationRule> sDefaultTopRules;
    static List<NotificationRule> sDefaultBottomRules;
    static volatile List<NotificationRule> sUserRules;
    private static boolean sUserRulesLoaded;

    static class UserRuleSettings {

        private static int CURRENT_VERSION = 1;

        private int version;

        public boolean zncPlaybackRuleEnabled = true;
        public NotificationSettings nickMentionRuleSettings;
        public NotificationSettings directMessageRuleSettings;
        public NotificationSettings directNoticeRuleSettings;
        public NotificationSettings channelNoticeRuleSettings;

        public List<NotificationRule> userRules;

    }

    private static void initDefaultRules() {
        sDefaultTopRules = new ArrayList<>();
        sDefaultBottomRules = new ArrayList<>();
        sNickMentionRule = new NotificationRule(R.string.notification_rule_nick, NotificationRule.AppliesToEntry.channelEvents(), "(^|[ ,:;@])${nick}($|[ ,:;'?])", true);
        sDirectMessageRule = new NotificationRule(R.string.notification_rule_direct, NotificationRule.AppliesToEntry.directMessages(), null);
        sDirectMessageRule.settings.mentionFormatting = false;
        sDirectNoticeRule = new NotificationRule(R.string.notification_rule_notice, NotificationRule.AppliesToEntry.directNotices(), null);
        sDirectNoticeRule.settings.mentionFormatting = false;
        sChannelNoticeRule = new NotificationRule(R.string.notification_rule_chan_notice, NotificationRule.AppliesToEntry.channelNotices(), null);
        sChannelNoticeRule.settings.noNotification = true;
        sZNCPlaybackRule = new NotificationRule(R.string.notification_rule_zncplayback, createZNCPlaybackAppliesToEntry(), null);
        sZNCPlaybackRule.settings.mentionFormatting = false;
        sZNCPlaybackRule.settings.noNotification = true;
        sZNCPlaybackRule.notEditable = true;
        sDefaultTopRules.add(NotificationRuleManager.sZNCPlaybackRule);
        sDefaultBottomRules.add(NotificationRuleManager.sNickMentionRule);
        sDefaultBottomRules.add(NotificationRuleManager.sDirectMessageRule);
        sDefaultBottomRules.add(NotificationRuleManager.sDirectNoticeRule);
        sDefaultBottomRules.add(NotificationRuleManager.sChannelNoticeRule);
    }

    static UserRuleSettings prepareUserRuleSettings(Reader reader) {
        UserRuleSettings settings = SettingsHelper.getGson().fromJson(reader,
                UserRuleSettings.class);
        // Parse and validate the entire replacement before publishing any rules.
        if (settings == null || settings.version < 0 ||
                settings.version > UserRuleSettings.CURRENT_VERSION ||
                settings.nickMentionRuleSettings == null || settings.directMessageRuleSettings == null ||
                settings.directNoticeRuleSettings == null || settings.channelNoticeRuleSettings == null ||
                settings.userRules == null)
            throw new IllegalArgumentException("Invalid notification rule settings");
        for (NotificationRule rule : settings.userRules) {
            if (rule == null || rule.settings == null || rule.getAppliesTo() == null ||
                    rule.getAppliesTo().contains(null))
                throw new IllegalArgumentException("Invalid notification rule");
            rule.updateRegex();
        }
        if (settings.version == 0) {
            settings.directMessageRuleSettings.mentionFormatting = false;
            settings.directNoticeRuleSettings.mentionFormatting = false;
        }
        return settings;
    }

    public static synchronized void loadUserRuleSettings(Reader reader) {
        installUserRuleSettings(prepareUserRuleSettings(reader));
    }

    static synchronized void installUserRuleSettings(UserRuleSettings settings) {
        sZNCPlaybackRule.settings.enabled = settings.zncPlaybackRuleEnabled;
        sNickMentionRule.settings = settings.nickMentionRuleSettings;
        sDirectMessageRule.settings = settings.directMessageRuleSettings;
        sDirectNoticeRule.settings = settings.directNoticeRuleSettings;
        sChannelNoticeRule.settings = settings.channelNoticeRuleSettings;
        sUserRules = new CopyOnWriteArrayList<>(settings.userRules);
        sUserRulesLoaded = true;
    }

    public static synchronized boolean loadUserRuleSettings(Context context) {
        if (sUserRulesLoaded) return true;
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), RULES_PATH));
        try (FileInputStream input = file.openRead();
             BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            loadUserRuleSettings(reader);
            return true;
        } catch (java.io.FileNotFoundException ignored) {
            // First launch: no saved rules yet.
        } catch (Exception error) {
            Log.w("NotificationRules", "Cannot read notification settings; preserving file", error);
        }
        sUserRulesLoaded = true;
        return false;
    }

    public static synchronized void saveUserRuleSettings(Context context, Writer writer) {
        UserRuleSettings settings = new UserRuleSettings();
        settings.version = UserRuleSettings.CURRENT_VERSION;
        settings.userRules = new ArrayList<>(getUserRules(context));
        settings.zncPlaybackRuleEnabled = sZNCPlaybackRule.settings.enabled;
        settings.nickMentionRuleSettings = sNickMentionRule.settings;
        settings.directMessageRuleSettings = sDirectMessageRule.settings;
        settings.directNoticeRuleSettings = sDirectNoticeRule.settings;
        settings.channelNoticeRuleSettings = sChannelNoticeRule.settings;
        SettingsHelper.getGson().toJson(settings, writer);
    }

    public static synchronized boolean saveUserRuleSettings(Context context) {
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), RULES_PATH));
        FileOutputStream stream = null;
        try {
            // Serialization must succeed before opening the replacement file.
            StringWriter writer = new StringWriter();
            saveUserRuleSettings(context, writer);
            byte[] data = writer.toString().getBytes(StandardCharsets.UTF_8);
            stream = file.startWrite();
            stream.write(data);
            stream.getFD().sync();
            file.finishWrite(stream);
            stream = null;
            // AtomicFile.finishWrite may only log rename failures on Android.
            if (!java.util.Arrays.equals(data, file.readFully()))
                throw new IOException("Notification settings commit verification failed");
            return true;
        } catch (IOException | RuntimeException error) {
            if (stream != null) file.failWrite(stream);
            Log.w("NotificationRules", "Cannot save notification settings", error);
            return false;
        }
    }

    public static List<NotificationRule> getUserRules(Context context) {
        List<NotificationRule> rules = sUserRules;
        if (rules != null) return rules;
        synchronized (NotificationRuleManager.class) {
            if (sUserRules == null) {
                loadUserRuleSettings(context);
                if (sUserRules == null)
                    sUserRules = new CopyOnWriteArrayList<>();
            }
            return sUserRules;
        }
    }

    public static List<NotificationRule> getDefaultTopRules() {
        return sDefaultTopRules;
    }

    public static List<NotificationRule> getDefaultBottomRules() {
        return sDefaultBottomRules;
    }

    private static NotificationRule.AppliesToEntry createZNCPlaybackAppliesToEntry() {
        NotificationRule.AppliesToEntry entry = NotificationRule.AppliesToEntry.any();
        entry.messageBatches = new ArrayList<>();
        entry.messageBatches.add("znc.in/playback");
        return entry;
    }

    static {
        initDefaultRules();
    }

}
