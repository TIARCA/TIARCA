package io.mrarm.irc.util;

import android.widget.TextView;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class AboutDialogUiTest {

    @Test
    public void compactBodyReplacesBlankRowsWithNewline() {
        TextView body = new TextView(ApplicationProvider.getApplicationContext());
        body.setText("first\n \t\n\nsecond");

        AboutDialogUi.compactBody(body);

        assertEquals("first\nsecond", body.getText().toString());
    }
}
