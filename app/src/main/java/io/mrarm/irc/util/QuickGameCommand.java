package io.mrarm.irc.util;

import java.util.concurrent.ThreadLocalRandom;

/** Local games with uniform results and the same wire format as /me. */
public final class QuickGameCommand {
    private QuickGameCommand() { }

    public static int parseSides(String argument) {
        if (argument.isEmpty()) return 6;
        if (!argument.matches("[0-9]+")) throw new IllegalArgumentException();
        int sides = Integer.parseInt(argument);
        if (sides < 2) throw new IllegalArgumentException();
        return sides;
    }

    public static int roll(int sides) {
        if (sides < 2) throw new IllegalArgumentException();
        return ThreadLocalRandom.current().nextInt(sides) + 1;
    }

    public static boolean heads() {
        return ThreadLocalRandom.current().nextBoolean();
    }

    public static String ircAction(String message) {
        return "\u0001ACTION " + message + "\u0001";
    }
}
