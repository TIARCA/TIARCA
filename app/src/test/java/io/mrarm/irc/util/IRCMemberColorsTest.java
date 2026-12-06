package io.mrarm.irc.util;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import io.mrarm.irc.R;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class IRCMemberColorsTest {

    @Test
    public void memberColorsFollowRowConfigurationInsteadOfGlobalPalette() {
        Context base = ApplicationProvider.getApplicationContext();
        Context light = withNightMode(base, Configuration.UI_MODE_NIGHT_NO);
        Context dark = withNightMode(base, Configuration.UI_MODE_NIGHT_YES);
        try {
            IRCColorUtils.loadColors(dark.getTheme(), R.style.AppTheme_IRCColors);
            assertEquals(Color.WHITE, IRCColorUtils.getColorById(light,
                    IRCColorUtils.COLOR_MEMBER_NORMAL));
            assertEquals(Color.BLACK, memberColor(light, IRCColorUtils.COLOR_MEMBER_NORMAL));
            assertEquals(0xFF0277BD, memberColor(light, IRCColorUtils.COLOR_MEMBER_VOICE));

            IRCColorUtils.loadColors(light.getTheme(), R.style.AppTheme_IRCColors);
            assertEquals(Color.BLACK, IRCColorUtils.getColorById(dark,
                    IRCColorUtils.COLOR_MEMBER_NORMAL));
            assertEquals(Color.WHITE, memberColor(dark, IRCColorUtils.COLOR_MEMBER_NORMAL));
            assertEquals(0xFF00FFFF, memberColor(dark, IRCColorUtils.COLOR_MEMBER_VOICE));
        } finally {
            IRCColorUtils.loadColors(base.getTheme(), R.style.AppTheme_IRCColors);
        }
    }

    @Test
    public void memberColorsPreserveExplicitPresetStyles() {
        Context base = ApplicationProvider.getApplicationContext();
        Context light = withNightMode(base, Configuration.UI_MODE_NIGHT_NO);
        Context dark = withNightMode(base, Configuration.UI_MODE_NIGHT_YES);
        assertEquals(0xFF6B3E26, IRCColorUtils.resolveMemberColor(light,
                R.style.AppTheme_HighContrast_IRCColors, IRCColorUtils.COLOR_MEMBER_VOICE));
        assertEquals(0xFF39FF14, IRCColorUtils.resolveMemberColor(dark,
                R.style.AppTheme_Terminal_IRCColors, IRCColorUtils.COLOR_MEMBER_NORMAL));
    }

    private static int memberColor(Context context, int id) {
        return IRCColorUtils.resolveMemberColor(context, R.style.AppTheme_IRCColors, id);
    }

    private static Context withNightMode(Context base, int nightMode) {
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode;
        return base.createConfigurationContext(configuration);
    }
}
