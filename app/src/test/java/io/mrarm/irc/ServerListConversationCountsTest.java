package io.mrarm.irc;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.assertArrayEquals;

public class ServerListConversationCountsTest {
    @Test public void countsChannelsAndQueriesSeparatelyUsingNetworkPrefixes() {
        assertArrayEquals(new int[]{2, 3}, ServerListAdapter.countConversations(
                Arrays.asList("#one", "&two", "Alice", "Bob", "Carol"),
                name -> "#&".indexOf(name.charAt(0)) >= 0));
        assertArrayEquals(new int[]{0, 1}, ServerListAdapter.countConversations(
                Arrays.asList(null, "", "Alice"), name -> name.startsWith("#")));
        assertArrayEquals(new int[]{0, 0}, ServerListAdapter.countConversations(
                Collections.emptyList(), name -> name.startsWith("#")));
        assertArrayEquals(new int[]{0, 0}, ServerListAdapter.countConversations(
                null, name -> name.startsWith("#")));
    }
}
