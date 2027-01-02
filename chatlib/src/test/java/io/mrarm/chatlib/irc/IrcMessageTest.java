package io.mrarm.chatlib.irc;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class IrcMessageTest {
    @Test public void tagsPrefixCommandAndTrailingText() throws Exception {
        IrcMessage m = new IrcMessage("@account=alice;label=a\\:b\\sc\\\\d\\r\\n\\q\\;flag;empty=  :Alice!ident@host  privmsg   #room  : hello  world ");
        assertEquals("PRIVMSG", m.command);
        assertEquals("Alice", m.prefix.getNick());
        assertEquals("ident", m.prefix.getUser());
        assertEquals("host", m.prefix.getHost());
        assertEquals(Arrays.asList("#room", " hello  world "), m.params);
        assertEquals("a;b c\\d\r\nq", m.tags.get("label"));
        assertTrue(m.tags.containsKey("flag"));
        assertNull(m.tags.get("flag"));
        assertEquals("", m.tags.get("empty"));
    }

    @Test public void emptyTrailingAndSeparators() throws Exception {
        assertTrue(new IrcMessage("PING   ").params.isEmpty());
        assertEquals(Arrays.asList(""), new IrcMessage("PING :").params);
        assertEquals(Arrays.asList("a", "b"), new IrcMessage("CMD a   b  ").params);
        assertNull(new IrcMessage("PING :token").prefix);
        assertEquals("001", new IrcMessage(":server 001 nick :welcome").command);
    }

    @Test public void incompleteLinesAreRejected() throws Exception {
        for (String line : Arrays.asList("@tag", "@tag ", ":nick", ":nick ", "@=x PING", ": PING")) {
            try {
                new IrcMessage(line);
                fail("Accepted incomplete line: " + line);
            } catch (InvalidMessageException expected) {}
        }
    }

    @Test public void registryCollisionIsAtomicAndRemovalIsOwned() throws Exception {
        CommandHandlerList registry = new CommandHandlerList();
        CommandHandler original = handler("JOIN");
        CommandHandler conflicting = handler("OTHER", "JOIN");
        registry.registerHandler(original);
        try {
            registry.registerHandler(conflicting);
            fail("Expected registration collision");
        } catch (IllegalStateException expected) {}
        assertNull(registry.findHandler("OTHER"));
        registry.unregisterHandler(conflicting);
        assertSame(original, registry.getHandlerFor("JOIN"));
        registry.unregisterHandler(original);
        assertNull(registry.findHandler("JOIN"));
    }

    private static CommandHandler handler(String... commands) {
        return new CommandHandler() {
            @Override public Object[] getHandledCommands() { return commands; }
            @Override public void handle(ServerConnectionData connection, MessagePrefix sender,
                    String command, List<String> params, Map<String, String> tags) {}
        };
    }
}
