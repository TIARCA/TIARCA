package io.mrarm.irc.lua;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class LuaEjectPlanTest {
    private List<String> check(String... lines) {
        return LuaEjectPlan.validate(Arrays.asList(lines), "#room", "Nick");
    }

    @Test public void acceptsGeneratedAndEditedCommandsInOrder() {
        List<String> expected = Arrays.asList(
                "TBAN #room 12h N:a:*!*@*.163.37.IP+Real?Name",
                "TBAN #room 6h m:U:*!*@*.uaf.163.37.IP",
                "MODE #room -v Nick", "KICK #room Nick :edited reason",
                "MODE #room +b R:account", "MODE #room +b Nick!*@*");
        assertEquals(expected, LuaEjectPlan.validate(expected, "#room", "Nick"));
        assertEquals(Collections.singletonList(expected.get(1)), check("/"+expected.get(1)));
    }

    @Test public void rejectsEntireInvalidPlanBeforeAnySend() {
        String good = "MODE #room +b Nick!*@*";
        for (String bad : Arrays.asList("MODE #other +b Nick!*@*",
                "KICK #room Other :reason", "MODE #room -v Other",
                "MODE #room +N", "OPER user pass", "PRIVMSG #room :message",
                "TBAN #room nope N:*!*@*.37.IP",
                "MODE #room +b :mask", "MODE #room +b one two",
                "MODE #room +b Nick!*@*\r\nQUIT", "MODE #room +b Nick!*@*\t",
                "KICK #room Nick :bad\0reason",
                "MODE #room +b " + "x".repeat(511), "")) {
            assertNull(bad, check(good, bad));
        }
        assertNull(check());
    }
}
