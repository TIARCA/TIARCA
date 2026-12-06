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
}
