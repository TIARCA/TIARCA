package io.mrarm.chatlib.irc;

import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickPrefixList;

public class ServerSupportList {

    private NickPrefixList nickPrefixes = new NickPrefixList("@+");
    private ModeList nickPrefixModes = new ModeList("ov");
    private ModeList channelTypes = new ModeList("#");
    private ModeList statusMessagePrefixes = new ModeList("");
    private ModeList channelModesList = new ModeList("b"); // has add&remove param
    private ModeList channelModesValueExactUnset = new ModeList("k"); // single value, has add&remove param
    private ModeList channelModesValue = new ModeList("l"); // single value, has add param
    private ModeList channelModesFlag = new ModeList("imnpst"); // no params
    // Advertised by RPL_ISUPPORT 005; null means not advertised.
    // The raw values are retained because extended-ban names are server-specific.
    private String extban;
    private String accountExtban;
    private int monitorLimit = -1;
    private int secureListWaitSeconds = -1;
    private boolean whoxSupported;
    // Raw NETWORK value advertised by ISUPPORT. Preserve server spelling; the
    // application canonicalizes it when deriving the durable IE namespace.
    private String network;

    public synchronized boolean isWhoxSupported() { return whoxSupported; }
    public synchronized void setWhoxSupported(boolean supported) { whoxSupported = supported; }
    public synchronized String getNetwork() { return network; }
    public synchronized void setNetwork(String value) {
        String clean = value == null ? null : value.trim();
        network = clean == null || clean.isEmpty() ? null : clean;
    }
    private IRCCaseMapping caseMapping = IRCCaseMapping.RFC1459;

    public synchronized String getExtban() { return extban; }
    public synchronized void setExtban(String value) { extban = value; }

    public synchronized String getAccountExtban() { return accountExtban; }
    public synchronized void setAccountExtban(String value) { accountExtban = value; }

    /** -1 means that the server did not advertise standard IRC MONITOR support. */
    public int getMonitorLimit() { return monitorLimit; }
    public void setMonitorLimit(int monitorLimit) { this.monitorLimit = monitorLimit; }

    /** -1 means that the server did not advertise InspIRCd SECURELIST support. */
    public int getSecureListWaitSeconds() { return secureListWaitSeconds; }
    public void setSecureListWaitSeconds(int secureListWaitSeconds) {
        this.secureListWaitSeconds = secureListWaitSeconds;
    }

    public IRCCaseMapping getCaseMapping() { return caseMapping; }
    public void setCaseMapping(IRCCaseMapping caseMapping) {
        this.caseMapping = caseMapping == null ? IRCCaseMapping.RFC1459 : caseMapping;
    }

    public NickPrefixList getSupportedNickPrefixes() {
        synchronized (this) {
            return nickPrefixes;
        }
    }

    public ModeList getSupportedNickPrefixModes() {
        synchronized (this) {
            return nickPrefixModes;
        }
    }

    public ModeList getSupportedChannelTypes() {
        return channelTypes;
    }

    public ModeList getSupportedStatusMessagePrefixes() {
        return statusMessagePrefixes;
    }

    /**
     * Returns the underlying channel for a STATUSMSG target (for example @#channel), or null
     * when the target is not a server-advertised status-message channel target.
     */
    public String getStatusMessageChannel(String target) {
        if (target == null || target.length() < 2 ||
                !statusMessagePrefixes.contains(target.charAt(0)))
            return null;
        String channel = target.substring(1);
        return !channel.isEmpty() && channelTypes.contains(channel.charAt(0)) ? channel : null;
    }

    public ModeList getSupportedListChannelModes() {
        return channelModesList;
    }

    public ModeList getSupportedValueExactUnsetChannelModes() {
        return channelModesValueExactUnset;
    }

    public ModeList getSupportedValueChannelModes() {
        return channelModesValue;
    }

    public ModeList getSupportedFlagChannelModes() {
        return channelModesFlag;
    }

    public void setSupportedNickPrefixes(NickPrefixList supportedNickPrefixes) {
        synchronized (this) {
            this.nickPrefixes = supportedNickPrefixes;
        }
    }

    public void setSupportedNickPrefixModes(ModeList nickPrefixModes) {
        synchronized (this) {
            this.nickPrefixModes = nickPrefixModes;
        }
    }

    public void setSupportedChannelTypes(ModeList channelTypes) {
        this.channelTypes = channelTypes;
    }

    public void setSupportedStatusMessagePrefixes(ModeList statusMessagePrefixes) {
        this.statusMessagePrefixes = statusMessagePrefixes == null ? new ModeList("") : statusMessagePrefixes;
    }

    public void setSupportedChannelModes(ModeList a, ModeList b, ModeList c, ModeList d) {
        channelModesList = a;
        channelModesValueExactUnset = b;
        channelModesValue = c;
        channelModesFlag = d;
    }

}
