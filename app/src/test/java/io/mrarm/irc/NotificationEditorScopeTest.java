package io.mrarm.irc;

import android.app.Activity;
import android.content.Context;
import android.view.ContextThemeWrapper;
import android.widget.FrameLayout;
import android.widget.Spinner;
import androidx.test.core.app.ApplicationProvider;
import io.mrarm.irc.config.NotificationRule;
import io.mrarm.irc.setting.SettingsListAdapter;
import io.mrarm.irc.util.EntryRecyclerViewAdapter;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class NotificationEditorScopeTest {
    @Test public void unavailableServerDoesNotBecomeAnyServerOnBinding() {
        Context context = new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                R.style.AppTheme_NoActionBar);
        NotificationRule.AppliesToEntry scope = NotificationRule.AppliesToEntry.any();
        UUID missing = UUID.randomUUID();
        scope.server = missing;
        EditNotificationSettingsActivity.RuleEntry entry =
                new EditNotificationSettingsActivity.RuleEntry(scope);
        entry.setCollapsed(false);
        SettingsListAdapter adapter = new SettingsListAdapter((Activity) null);
        adapter.add(entry);
        EntryRecyclerViewAdapter.EntryHolder holder = adapter.onCreateViewHolder(
                new FrameLayout(context), adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);
        Spinner spinner = holder.itemView.findViewById(R.id.server);
        assertTrue(spinner.getSelectedItemPosition() > 0);
        holder.unbind();
        assertEquals(missing, scope.server);
        // An explicit choice of Any server is still permitted.
        spinner.setSelection(0);
        holder.unbind();
        assertNull(scope.server);
    }
}
