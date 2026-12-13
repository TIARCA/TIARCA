package io.mrarm.irc.chat;

import androidx.recyclerview.widget.RecyclerView;
import io.mrarm.chatlib.dto.StatusMessageInfo;
import io.mrarm.chatlib.dto.StatusMessageList;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ServerStatusMessagesAdapterTest {
    private static StatusMessageInfo row(String text) {
        return new StatusMessageInfo("server", new Date(0),
                StatusMessageInfo.MessageType.MOTD, text);
    }

    @Test public void evictionDropsExpandedStateAndKeepsRemainingRows() {
        StatusMessageInfo first = row("first"), second = row("second"), third = row("third");
        List<StatusMessageInfo> rows = new ArrayList<>(Arrays.asList(first, second));
        ServerStatusMessagesAdapter adapter = new ServerStatusMessagesAdapter(null, new StatusMessageList(rows));
        adapter.toggleExpandItem(0);
        adapter.toggleExpandItem(1);
        List<String> events = new ArrayList<>();
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() { events.add("full"); }
            @Override public void onItemRangeRemoved(int start, int count) {
                events.add("remove:" + start + ":" + count);
            }
            @Override public void onItemRangeInserted(int start, int count) {
                events.add("insert:" + start + ":" + count);
            }
        });
        adapter.appendLiveMessage(third, 2);
        assertEquals(Arrays.asList(second, third), rows);
        assertEquals(2, adapter.getItemCount());
        assertFalse(adapter.isExpanded(first));
        assertTrue(adapter.isExpanded(second));
        assertFalse(adapter.isExpanded(third));
        assertEquals(Arrays.asList("remove:0:1", "insert:1:1"), events);
    }

    @Test public void appendBelowLimitOnlyInserts() {
        List<StatusMessageInfo> rows = new ArrayList<>();
        ServerStatusMessagesAdapter adapter = new ServerStatusMessagesAdapter(null, new StatusMessageList(rows));
        StatusMessageInfo first = row("first");
        adapter.appendLiveMessage(first, 200);
        assertEquals(1, adapter.getItemCount());
        assertSame(first, rows.get(0));
    }
}
