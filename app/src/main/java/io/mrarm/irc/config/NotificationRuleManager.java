package io.mrarm.irc.config;

import android.content.Context;

import java.io.File;
import android.util.Log;
import java.util.concurrent.CopyOnWriteArrayList;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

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

        private static final int CURRENT_VERSION = 1;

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
        try (Reader reader=BackupManager.openAtomicReader(new File(context.getFilesDir(),RULES_PATH))) {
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

    private static UserRuleSettings snapshot(Context context) {
        UserRuleSettings settings = new UserRuleSettings();
        settings.version = UserRuleSettings.CURRENT_VERSION;
        settings.userRules = new ArrayList<>(getUserRules(context));
        settings.zncPlaybackRuleEnabled = sZNCPlaybackRule.settings.enabled;
        settings.nickMentionRuleSettings = sNickMentionRule.settings;
        settings.directMessageRuleSettings = sDirectMessageRule.settings;
        settings.directNoticeRuleSettings = sDirectNoticeRule.settings;
        settings.channelNoticeRuleSettings = sChannelNoticeRule.settings;
        return settings;
    }

    static synchronized java.io.InputStream exportSettings(Context context) {
        return BackupManager.jsonStream(snapshot(context));
    }

    public static synchronized void saveUserRuleSettings(Context context, Writer writer) {
        SettingsHelper.getGson().toJson(snapshot(context), writer);
    }

    private static boolean persist(Context context, UserRuleSettings settings) {
        return BackupManager.persistJson(context,RULES_PATH,settings,"NotificationRules");
    }

    public static synchronized boolean saveUserRuleSettings(Context context) {
        return persist(context, snapshot(context));
    }

    /** Restore a preflighted section without replacing the active rules on write failure. */
    static synchronized boolean restoreUserRuleSettings(Context context, UserRuleSettings prepared) {
        prepared.version = UserRuleSettings.CURRENT_VERSION;
        if (!persist(context, prepared)) return false;
        installUserRuleSettings(prepared);
        return true;
    }

    /** Default selective restore policy: merge user rules by case-insensitive name. */
    static synchronized boolean mergeUserRuleSettings(Context context,UserRuleSettings incoming) {
        UserRuleSettings merged=snapshot(context);
        Map<String,NotificationRule> byName=new LinkedHashMap<>();
        for(NotificationRule rule:merged.userRules)byName.put(rule.getName().toLowerCase(java.util.Locale.ROOT),rule);
        List<NotificationRule> incomingRules=incoming.userRules==null?new ArrayList<>():incoming.userRules;
        for(NotificationRule rule:incomingRules) {
            String key=rule.getName().toLowerCase(java.util.Locale.ROOT);
            byName.put(key,copyRule(rule));
        }
        merged.userRules=new ArrayList<>(byName.values());
        merged.zncPlaybackRuleEnabled=incoming.zncPlaybackRuleEnabled;
        merged.nickMentionRuleSettings=incoming.nickMentionRuleSettings;
        merged.directMessageRuleSettings=incoming.directMessageRuleSettings;
        merged.directNoticeRuleSettings=incoming.directNoticeRuleSettings;
        merged.channelNoticeRuleSettings=incoming.channelNoticeRuleSettings;
        return restoreUserRuleSettings(context,merged);
    }

    /** Detached draft: edits must not mutate active rules before disk commit. */
    public static synchronized NotificationRule copyRule(NotificationRule rule) {
        NotificationRule copy = SettingsHelper.getGson().fromJson(
                SettingsHelper.getGson().toJson(rule), NotificationRule.class);
        copy.notEditable = rule.notEditable;
        copy.updateRegex();
        return copy;
    }

    /** Commit a new or edited rule before exposing it to message processing. */
    public static synchronized boolean saveEditedRule(Context context, NotificationRule original,
                                                       NotificationRule draft) {
        UserRuleSettings settings = snapshot(context);
        boolean builtin = original != null && (sDefaultTopRules.contains(original)
                || sDefaultBottomRules.contains(original));
        if (original == null) {
            settings.userRules.add(draft);
        } else if (original == sZNCPlaybackRule) {
            settings.zncPlaybackRuleEnabled = draft.settings.enabled;
        } else if (original == sNickMentionRule) {
            settings.nickMentionRuleSettings = draft.settings;
        } else if (original == sDirectMessageRule) {
            settings.directMessageRuleSettings = draft.settings;
        } else if (original == sDirectNoticeRule) {
            settings.directNoticeRuleSettings = draft.settings;
        } else if (original == sChannelNoticeRule) {
            settings.channelNoticeRuleSettings = draft.settings;
        } else {
            int index = settings.userRules.indexOf(original);
            if (index < 0) return false; // rule removed or replaced while editing
            settings.userRules.set(index, draft);
        }
        if (!persist(context, settings)) return false;
        if (builtin) {
            if (original == sZNCPlaybackRule)
                original.settings.enabled = draft.settings.enabled;
            else
                original.settings = draft.settings;
        } else {
            sUserRules = new CopyOnWriteArrayList<>(settings.userRules);
        }
        return true;
    }

    /** Atomic list replacement, rejecting a stale editor/drag snapshot. */
    public static synchronized boolean saveUserRuleList(Context context,
            List<NotificationRule> expected, List<NotificationRule> replacement) {
        UserRuleSettings settings = snapshot(context);
        if (!settings.userRules.equals(expected)) return false;
        settings.userRules = new ArrayList<>(replacement);
        if (!persist(context, settings)) return false;
        sUserRules = new CopyOnWriteArrayList<>(settings.userRules);
        return true;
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
