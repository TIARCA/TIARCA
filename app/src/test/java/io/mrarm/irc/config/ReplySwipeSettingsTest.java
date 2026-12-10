package io.mrarm.irc.config;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ReplySwipeSettingsTest {

    @Test
    public void defaultsLegacyBackupsAndExplicitModeUseTheSamePreferenceRules() {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences("reply-swipe-test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        assertEquals(ReplySwipeSettings.MESSAGE, ReplySwipeSettings.getMode(prefs));

        prefs.edit().putBoolean(ChatSettings.PREF_REPLY_SWIPE_ENABLED, false).commit();
        assertEquals(ReplySwipeSettings.CUSTOM, ReplySwipeSettings.getMode(prefs));

        prefs.edit().putString(ChatSettings.PREF_REPLY_SWIPE_MODE, ReplySwipeSettings.NICKNAME).commit();
        assertEquals(ReplySwipeSettings.NICKNAME, ReplySwipeSettings.getMode(prefs));

        prefs.edit().clear().commit();
        assertEquals(ReplySwipeSettings.MESSAGE, ReplySwipeSettings.getMode(prefs));
    }
    @Test
    public void migrationSeparatesOldNicknameAndBodyModes() {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences("reply-swipe-migration", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        ReplySwipeSettings.migrateLegacyIfNeeded(prefs);
        assertEquals(false, prefs.contains(ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION));
        prefs.edit().putString(ChatSettings.PREF_REPLY_SWIPE_MODE, ReplySwipeSettings.NICKNAME)
                .putString(ChatSettings.PREF_NICK_SWIPE_LEFT_CHANNEL_ACTION, "private").commit();
        ReplySwipeSettings.migrateLegacyIfNeeded(prefs);
        assertEquals("reply", prefs.getString(ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION, null));
        assertEquals("reply", prefs.getString(ChatSettings.PREF_NICK_SWIPE_RIGHT_PRIVATE_ACTION, null));
        assertEquals("private", prefs.getString(ChatSettings.PREF_NICK_SWIPE_LEFT_CHANNEL_ACTION, null));
        assertEquals(false, prefs.contains(ChatSettings.PREF_REPLY_SWIPE_MODE));
        prefs.edit().putString(ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION, "copy").commit();
        ReplySwipeSettings.migrateLegacyIfNeeded(prefs);
        assertEquals("copy", prefs.getString(ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION, null));
        prefs.edit().clear().putBoolean(ChatSettings.PREF_REPLY_SWIPE_ENABLED, true).commit();
        ReplySwipeSettings.migrateLegacyIfNeeded(prefs);
        assertEquals("reply", prefs.getString(ChatSettings.PREF_BODY_SWIPE_RIGHT_CHANNEL_ACTION, null));
        assertEquals("reply", prefs.getString(ChatSettings.PREF_BODY_SWIPE_RIGHT_PRIVATE_ACTION, null));
        assertEquals("mention", prefs.getString(ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION, null));
        assertEquals("copy", prefs.getString(ChatSettings.PREF_NICK_SWIPE_RIGHT_PRIVATE_ACTION, null));
        prefs.edit().clear().putBoolean(ChatSettings.PREF_REPLY_SWIPE_ENABLED, false).commit();
        ReplySwipeSettings.migrateLegacyIfNeeded(prefs);
        assertEquals(false, prefs.contains(ChatSettings.PREF_BODY_SWIPE_RIGHT_CHANNEL_ACTION));
        assertEquals("mention", prefs.getString(ChatSettings.PREF_NICK_SWIPE_RIGHT_CHANNEL_ACTION, null));
        prefs.edit().clear().commit();
    }
}
