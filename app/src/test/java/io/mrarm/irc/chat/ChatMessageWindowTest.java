package io.mrarm.irc.chat;

import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;

public class ChatMessageWindowTest {
    @Test public void windowDoesNotTrimBelowBudget() {
        assertArrayEquals(new int[]{0,500},ChatMessagesAdapter.windowBounds(500,true,i->true));
    }
    @Test public void releaseOldEdgeReservesRoomForDayMarker() {
        assertArrayEquals(new int[]{251,650},ChatMessagesAdapter.windowBounds(650,true,i->i!=0));
        assertArrayEquals(new int[]{250,650},ChatMessagesAdapter.windowBounds(650,true,i->i!=0&&i!=250));
    }
    @Test public void releaseNewEdgeDoesNotRetainDanglingDayMarker() {
        assertArrayEquals(new int[]{0,399},ChatMessagesAdapter.windowBounds(650,false,i->i!=0&&i!=399));
        assertArrayEquals(new int[]{0,400},ChatMessagesAdapter.windowBounds(650,false,i->i!=0));
    }
}
