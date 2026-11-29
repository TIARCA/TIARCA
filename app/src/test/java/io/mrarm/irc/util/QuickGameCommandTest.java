package io.mrarm.irc.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class QuickGameCommandTest {
    @Test
    public void parsesDefaultAndCustomDice() {
        assertEquals(6, QuickGameCommand.parseSides(""));
        assertEquals(20, QuickGameCommand.parseSides("20"));
        assertEquals(Integer.MAX_VALUE, QuickGameCommand.parseSides("2147483647"));
    }

    @Test
    public void rejectsInvalidSides() {
        for (String invalid : new String[]{"0", "1", "-6", "2.5", "abc", "6 20", "2147483648"})
            assertThrows(IllegalArgumentException.class, () -> QuickGameCommand.parseSides(invalid));
    }

    @Test
    public void rollsStayWithinInclusiveRange() {
        for (int sides : new int[]{2, 6, 20, Integer.MAX_VALUE}) {
            for (int i = 0; i < 1000; i++) {
                int result = QuickGameCommand.roll(sides);
                assertTrue(result >= 1 && result <= sides);
            }
        }
    }

    @Test
    public void encodesActionWithoutDuplicatingNickname() {
        assertEquals("\u0001ACTION rolls a die\u0001", QuickGameCommand.ircAction("rolls a die"));
    }
}
