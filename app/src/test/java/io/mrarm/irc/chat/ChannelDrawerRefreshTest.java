package io.mrarm.irc.chat;

import androidx.recyclerview.widget.RecyclerView;
import io.mrarm.chatlib.dto.NickWithPrefix;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChannelDrawerRefreshTest {
    @Test public void closedDrawerPublishesLatestChannelOnceOnOpening() {
        ChannelInfoAdapter adapter = new ChannelInfoAdapter();
        int[] refreshes = {0};
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() { refreshes[0]++; }
        });
        adapter.setDrawerVisible(false);
        adapter.setData(null, "#first", null, null, null,
                Collections.singletonList(new NickWithPrefix("Alpha", null)));
        adapter.setData(null, "#second", null, null, null,
                Collections.nCopies(30, new NickWithPrefix("Beta", null)));
        assertEquals(0, refreshes[0]);
        assertEquals("Beta", adapter.getMembers().get(0).getNick());
        assertEquals(3, adapter.getItemCount());
        adapter.setDrawerVisible(true);
        adapter.setDrawerVisible(true);
        assertEquals(1, refreshes[0]);
        assertEquals(34, adapter.getItemCount());
        assertEquals(ChannelInfoAdapter.TYPE_SEARCH, adapter.getItemViewType(2));
        adapter.setData(null, "#second", null, null, null, Collections.emptyList());
        assertEquals(3, adapter.getItemCount());
        assertEquals(2, refreshes[0]);
    }
}
