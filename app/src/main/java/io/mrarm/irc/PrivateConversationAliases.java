package io.mrarm.irc;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure-Java alias resolution for private IRC conversations. */
final class PrivateConversationAliases {
    static boolean sameVerifiedSession(Object expected, Object current) {
        return expected != null && expected == current;
    }


    private PrivateConversationAliases() {
    }

    /** Records a NICK change while keeping one acyclic alias set for the private query. */
    static void recordNickChange(Map<String, String> aliases, String oldNick, String newNick) {
        if (aliases == null || oldNick == null || newNick == null ||
                oldNick.equalsIgnoreCase(newNick))
            return;

        String oldKey = oldNick.toLowerCase(Locale.ROOT);
        String newKey = newNick.toLowerCase(Locale.ROOT);

        // Historical names of the same query follow the new current nickname directly.
        for (Map.Entry<String, String> alias : aliases.entrySet()) {
            if (alias.getValue() != null && alias.getValue().equalsIgnoreCase(oldNick))
                alias.setValue(newNick);
        }

        // The current nickname can never also be an alias source. This breaks A -> B -> A.
        aliases.remove(newKey);
        aliases.put(oldKey, newNick);
    }

    static String resolve(Map<String, String> aliases, String nick) {
        return nick == null ? null : aliases.getOrDefault(nick.toLowerCase(Locale.ROOT), nick);
    }

    static boolean hasVisibleConversationForCurrentNick(List<String> visibleChannels,
                                                        Map<String, String> aliases,
                                                        String currentNick) {
        if (visibleChannels == null || aliases == null || currentNick == null)
            return false;
        for (String visible : visibleChannels) {
            if (currentNick.equalsIgnoreCase(resolve(aliases, visible)))
                return true;
        }
        return false;
    }

    /** Collapse several backing query names into the same validated visible nickname. */
    static void addVisible(List<String> visible,Map<String,String> aliases,String channel) {
        String resolved=resolve(aliases,channel);
        if(resolved==null)return;
        for(String existing:visible)
            if(existing.equalsIgnoreCase(resolved))return;
        visible.add(resolved);
    }

    static List<String> buildCloseTargets(Map<String, String> aliases, String visibleNick) {
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        if (visibleNick == null || visibleNick.isEmpty())
            return new ArrayList<>();
        for (Map.Entry<String, String> alias : aliases.entrySet())
            if (visibleNick.equalsIgnoreCase(alias.getValue()))
                targets.add(alias.getKey());
        // The visible nickname may also have its own chatlib query entry.
        targets.add(visibleNick);
        return new ArrayList<>(targets);
    }
}
