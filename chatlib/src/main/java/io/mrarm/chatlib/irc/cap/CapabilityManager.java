package io.mrarm.chatlib.irc.cap;

import io.mrarm.chatlib.irc.ServerConnectionData;

import java.io.IOException;
import java.util.*;

public class CapabilityManager {

    private ServerConnectionData connection;
    private Map<String, List<Capability>> supportedCapabilities = new HashMap<>();
    private volatile List<Capability> enabledCapabilities = Collections.emptyList();
    private Set<Integer> negotationFinishLocks = new HashSet<>();
    private int nextNegotiationFinishLockId = 0;
    private boolean negotiationFinished = false;
    private boolean negotiationFinishWaitingForLocks = false;

    public CapabilityManager(ServerConnectionData connection) {
        this.connection = connection;
    }

    public void reset() {
        setEnabledCapabilities(Collections.emptyList());
        negotationFinishLocks.clear();
        negotiationFinished=false;
        negotiationFinishWaitingForLocks=false;
    }

    public void addDefaultCapabilities() {
        registerCapability(new CapNotifyCapability());
        registerCapability(new BatchCapability());
        registerCapability(new ServerTimeCapability());
        registerCapability(new MultiPrefixCapability());
        registerCapability(new AwayNotifyCapability());
        registerCapability(new AccountTagCapability());
        registerCapability(new MessageTagsCapability());
        registerCapability(new EchoMessageCapability());
        registerCapability(new ExtendedJoinCapability());
        registerCapability(new AccountNotifyCapability());
        registerCapability(new ChghostCapability());
        registerCapability(new ZNCSelfMessageCapability());
    }

    public <T extends Capability> T getCapability(Class<? extends T> type) {
        for (List<Capability> cl : supportedCapabilities.values()) {
            for (Capability c : cl) {
                if (c.getClass().equals(type))
                    return type.cast(c);
            }
        }
        return null;
    }

    public List<Capability> getEnabledCapabilities() {
        return enabledCapabilities;
    }

    public boolean isEnabled(String name) {
        for (Capability capability : enabledCapabilities)
            for (String enabledName : capability.getNames())
                if (enabledName.equals(name))
                    return true;
        return false;
    }

    public void registerCapability(Capability capability) {
        for (String name : capability.getNames()) {
            if (!supportedCapabilities.containsKey(name))
                supportedCapabilities.put(name, new ArrayList<>());
            supportedCapabilities.get(name).add(capability);
        }
    }

    private void setEnabledCapabilities(List<Capability> capabilities) {
        List<Capability> previous = enabledCapabilities;
        for (Capability cap : previous) {
            if (!capabilities.contains(cap)) {
                connection.getCommandHandlerList().unregisterHandler(cap);
                cap.onDisabled(connection);
            }
        }
        for (Capability cap : capabilities) {
            if (!previous.contains(cap)) {
                connection.getCommandHandlerList().registerHandler(cap);
                cap.onEnabled(connection);
            }
        }
        enabledCapabilities = Collections.unmodifiableList(new ArrayList<>(capabilities));
    }

    public void onServerCapabilityList(List<CapabilityEntryPair> capabilities) {
        List<String> requestedCapabilities = onNewServerCapabilitiesAvailable(capabilities);
        if (requestedCapabilities.size() == 0 && !negotiationFinished) {
            endCapabilityNegotiation();
        }
    }

    public List<String> onNewServerCapabilitiesAvailable(List<CapabilityEntryPair> capabilities) {
        List<String> requestedCapabilities = new ArrayList<>();
        for (CapabilityEntryPair capability : capabilities) {
            if (supportedCapabilities.containsKey(capability.getName())) {
                for (Capability s : supportedCapabilities.get(capability.getName())) {
                    if (!s.shouldEnableCapability(connection, capability))
                        continue;
                    requestedCapabilities.add(capability.getName());
                    break;
                }
            }
        }

        if (requestedCapabilities.size() > 0)
            requestCapabilities(requestedCapabilities);
        return requestedCapabilities;
    }

    public void onServerCapabilitiesRemoved(List<String> removeCapabilities) {
        List<Capability> remaining = new ArrayList<>(enabledCapabilities);
        remaining.removeIf(capability -> {
            for (String name : capability.getNames())
                if (removeCapabilities.contains(name))
                    return true;
            return false;
        });
        setEnabledCapabilities(remaining);
    }

    public void onCapabilitiesAck(List<String> capabilities) {
        List<Capability> newCapabilities = new ArrayList<>(enabledCapabilities);
        for (String capability : capabilities) {
            if (capability.startsWith("-")) {
                final String removedName = capability.substring(1);
                newCapabilities.removeIf(cap -> Arrays.asList(cap.getNames()).contains(removedName));
                continue;
            }
            if (supportedCapabilities.containsKey(capability)) {
                Capability s = supportedCapabilities.get(capability).get(0);
                if (s != null && !newCapabilities.contains(s))
                    newCapabilities.add(s);
            }
        }
        setEnabledCapabilities(newCapabilities);

        if (!negotiationFinished)
            endCapabilityNegotiation();
    }

    public int lockNegotationFinish() {
        int ret = nextNegotiationFinishLockId++;
        negotationFinishLocks.add(ret);
        return ret;
    }

    public void removeNegotationFinishLock(int id) {
        negotationFinishLocks.remove(id);
        if (negotationFinishLocks.size() == 0 && negotiationFinishWaitingForLocks && !negotiationFinished)
            endCapabilityNegotiation();
    }

    private void requestCapabilities(List<String> capabilities) {
        // TODO: Somehow handle a situation where the resulting string is larger than the maximal allowed message
        // length (specs don't really mention what should be done in this case ?)
        StringBuilder capsBuilder = new StringBuilder();
        boolean f = true;
        for (String cap : capabilities) {
            if (f)
                f = false;
            else
                capsBuilder.append(' ');
            capsBuilder.append(cap);
        }
        try {
            connection.getApi().sendCommand("CAP", true, "REQ", capsBuilder.toString());
        } catch (IOException ignored) {
        }
    }

    private void endCapabilityNegotiation() {
        if (negotationFinishLocks.size() > 0) {
            negotiationFinishWaitingForLocks = true;
            return;
        }
        negotiationFinished = true;
        negotiationFinishWaitingForLocks = false;
        try {
            connection.getApi().sendCommand("CAP", false, "END");
        } catch (IOException ignored) {
        }
    }

}
