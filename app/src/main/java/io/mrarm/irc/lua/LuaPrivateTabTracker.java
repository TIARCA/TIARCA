package io.mrarm.irc.lua;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Tracks only PVTs created by successful script sends in this app process. Main thread only. */
final class LuaPrivateTabTracker {
    private static final class Owned {
        final String scriptId;
        final String nick;
        Owned(String scriptId, String nick) {
            this.scriptId = scriptId;
            this.nick = nick;
        }
    }

    private final Map<String, Map<String, Owned>> byServer = new HashMap<>();

    void track(String server, String scriptId, String nick) {
        if (server == null || scriptId == null || nick == null || nick.isEmpty()) return;
        byServer.computeIfAbsent(server, ignored -> new LinkedHashMap<>())
                .putIfAbsent(nick.toLowerCase(Locale.ROOT), new Owned(scriptId, nick));
    }

    void prune(String server, List<String> currentlyOpen) {
        Map<String, Owned> tabs = byServer.get(server);
        if (tabs == null) return;
        Set<String> open = new HashSet<>();
        if (currentlyOpen != null) {
            for (String nick : currentlyOpen)
                if (nick != null) open.add(nick.toLowerCase(Locale.ROOT));
        }
        tabs.keySet().retainAll(open);
        if (tabs.isEmpty()) byServer.remove(server);
    }

    /** Preserve ownership across a confirmed rename, never claim a pre-existing manual tab. */
    void reconcile(String server,List<String> previouslyOpen,List<String> currentlyOpen,
                   java.util.function.Function<String,String> resolveAlias) {
        Map<String,Owned> tabs=byServer.get(server);
        if(tabs==null)return;
        Set<String> previous=new HashSet<>(), open=new HashSet<>();
        if(previouslyOpen!=null)for(String nick:previouslyOpen)
            if(nick!=null)previous.add(nick.toLowerCase(Locale.ROOT));
        if(currentlyOpen!=null)for(String nick:currentlyOpen)
            if(nick!=null)open.add(nick.toLowerCase(Locale.ROOT));
        Map<String,Owned> moved=new LinkedHashMap<>();
        Set<String> conflicts=new HashSet<>();
        for(Owned owned:new ArrayList<>(tabs.values())) {
            if(open.contains(owned.nick.toLowerCase(Locale.ROOT)))continue;
            String resolved=resolveAlias.apply(owned.nick);
            if(resolved==null)continue;
            String key=resolved.toLowerCase(Locale.ROOT);
            if(!open.contains(key)||previous.contains(key))continue;
            Owned other=moved.putIfAbsent(key,new Owned(owned.scriptId,resolved));
            if(other!=null&&!other.scriptId.equals(owned.scriptId))conflicts.add(key);
        }
        prune(server,currentlyOpen);
        for(Map.Entry<String,Owned> move:moved.entrySet())
            if(!conflicts.contains(move.getKey()))
                track(server,move.getValue().scriptId,move.getValue().nick);
    }

    List<String> take(String server, String scriptId, List<String> currentlyOpen) {
        prune(server, currentlyOpen);
        List<String> result = new ArrayList<>();
        Map<String, Owned> tabs = byServer.get(server);
        if (tabs == null) return result;
        List<String> remove = new ArrayList<>();
        for (Map.Entry<String, Owned> entry : tabs.entrySet()) {
            if (entry.getValue().scriptId.equals(scriptId)) {
                result.add(entry.getValue().nick);
                remove.add(entry.getKey());
            }
        }
        for (String nick : remove) tabs.remove(nick);
        if (tabs.isEmpty()) byServer.remove(server);
        return result;
    }

    String ownerScriptId(String server, String nick) {
        Map<String, Owned> tabs = byServer.get(server);
        Owned entry = tabs == null || nick == null ? null :
                tabs.get(nick.toLowerCase(Locale.ROOT));
        return entry == null ? null : entry.scriptId;
    }

    boolean hasTracked(String server) {
        return byServer.containsKey(server);
    }
}
