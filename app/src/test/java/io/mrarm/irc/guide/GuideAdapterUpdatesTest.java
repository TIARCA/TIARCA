package io.mrarm.irc.guide;

import androidx.recyclerview.widget.RecyclerView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GuideAdapterUpdatesTest {
    @Test public void filteringRebindsNewSectionHeaderWithoutFullRefresh() throws Exception {
        List<GuideCatalog.Entry> entries = GuideCatalog.parse("{\"entries\":["
                + "{\"id\":\"a\",\"category\":\"basic\",\"title\":\"A\",\"summary\":\"a\",\"body\":\"a\"},"
                + "{\"id\":\"b\",\"category\":\"basic\",\"title\":\"B\",\"summary\":\"b\",\"body\":\"b\"}]}");
        GuideAdapter adapter = new GuideAdapter(RuntimeEnvironment.getApplication(), null, false);
        adapter.show(entries);
        List<String> events = new ArrayList<>();
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() { events.add("full"); }
            @Override public void onItemRangeRemoved(int start, int count) { events.add("remove:" + count); }
            @Override public void onItemRangeChanged(int start, int count, Object payload) {
                events.add("change:" + count);
            }
        });
        adapter.show(Collections.singletonList(entries.get(1)));
        assertEquals(1, adapter.getItemCount());
        assertTrue(events.contains("remove:1"));
        assertTrue(events.contains("change:1"));
        assertFalse(events.contains("full"));
        events.clear();
        adapter.show(Collections.singletonList(entries.get(1)));
        assertTrue(events.isEmpty());
    }
}
