package io.mrarm.chatlib.irc.handlers;

import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickPrefixList;
import io.mrarm.chatlib.irc.*;

import java.util.List;
import java.util.Map;

public class ISupportCommandHandler implements CommandHandler {

    public static final int RPL_ISUPPORT = 5;

    public static final String PARAM_PREFIX_LIST = "PREFIX";
    public static final String PARAM_CHANTYPES = "CHANTYPES";
    public static final String PARAM_STATUSMSG = "STATUSMSG";
    public static final String PARAM_CHANMODES = "CHANMODES";
    public static final String PARAM_EXCEPTS = "EXCEPTS";
    public static final String PARAM_EXTBAN = "EXTBAN";
    public static final String PARAM_ACCOUNTEXTBAN = "ACCOUNTEXTBAN";
    public static final String PARAM_MONITOR = "MONITOR";
    public static final String PARAM_SECURELIST = "SECURELIST";
    public static final String PARAM_CASEMAPPING = "CASEMAPPING";
    public static final String PARAM_NETWORK = "NETWORK";
    public static final String PARAM_WHOX = "WHOX";

    @Override
    public Object[] getHandledCommands() {
        return new Object[] { RPL_ISUPPORT };
    }

    @Override
    public void handle(ServerConnectionData connection, MessagePrefix sender, String command, List<String> params,
                       Map<String, String> tags)
            throws InvalidMessageException {
        int count = params.size() - 1;
        for (int i = 0; i < count; i++) {
            String param = params.get(i);
            String value = null;
            boolean remove = false;
            if (param.startsWith("-")) {
                remove = true;
                param = param.substring(1);
            }
            int iof = param.indexOf('=');
            if (iof != -1) {
                value = param.substring(iof + 1);
                param = param.substring(0, iof);
            }
            handle(connection.getSupportList(), param, value, remove);
            if (param.equalsIgnoreCase(PARAM_NETWORK))
                connection.notifyNetworkSupportChanged(connection.getSupportList().getNetwork());
        }
    }

    private void handle(ServerSupportList supportList, String param, String value, boolean remove) {
        if (param.equals(PARAM_PREFIX_LIST)) {
            if (value.startsWith("(")) {
                int iof = value.indexOf(')');
                if (iof != -1) {
                    supportList.setSupportedNickPrefixModes(new ModeList(value.substring(1, iof)));
                    value = value.substring(iof + 1);
                }
            }
            supportList.setSupportedNickPrefixes(new NickPrefixList(value));
        } else if (param.equals(PARAM_CHANTYPES)) {
            supportList.setSupportedChannelTypes(new ModeList(value));
        } else if (param.equals(PARAM_STATUSMSG)) {
            supportList.setSupportedStatusMessagePrefixes(new ModeList(
                    remove || value == null ? "" : value));
        } else if (param.equals(PARAM_CHANMODES)) {
            String[] modes = value.split(",", -1);
            supportList.setSupportedChannelModes(new ModeList(modes[0]), new ModeList(modes[1]), new ModeList(modes[2]),
                    new ModeList(modes[3]));
        } else if (param.equals(PARAM_EXCEPTS)) {
            char mode = (value != null && !value.isEmpty()) ? value.charAt(0) : 'e';
            ModeList list = supportList.getSupportedListChannelModes();
            if (!remove && !list.contains(mode)) {
                supportList.setSupportedChannelModes(
                        new ModeList(list.toString() + mode),
                        supportList.getSupportedValueExactUnsetChannelModes(),
                        supportList.getSupportedValueChannelModes(),
                        supportList.getSupportedFlagChannelModes()
                );
            } else if (remove && list.contains(mode)) {
                int idx = list.find(mode);
                String str = list.toString();
                supportList.setSupportedChannelModes(
                        new ModeList(str.substring(0, idx) + str.substring(idx + 1)),
                        supportList.getSupportedValueExactUnsetChannelModes(),
                        supportList.getSupportedValueChannelModes(),
                        supportList.getSupportedFlagChannelModes()
                );
            }
        } else if (param.equals(PARAM_EXTBAN)) {
            supportList.setExtban(remove ? null : value);
        } else if (param.equals(PARAM_ACCOUNTEXTBAN)) {
            supportList.setAccountExtban(remove ? null : value);
        } else if (param.equals(PARAM_MONITOR)) {
            try { supportList.setMonitorLimit(remove ? -1 : Integer.parseInt(value)); }
            catch (NumberFormatException | NullPointerException ignored) { supportList.setMonitorLimit(-1); }
        } else if (param.equals(PARAM_SECURELIST)) {
            try {
                supportList.setSecureListWaitSeconds(remove ? -1 :
                        Math.max(0, Integer.parseInt(value)));
            } catch (NumberFormatException | NullPointerException ignored) {
                supportList.setSecureListWaitSeconds(-1);
            }
        } else if (param.equals(PARAM_WHOX)) {
            supportList.setWhoxSupported(!remove);
        } else if (param.equals(PARAM_CASEMAPPING)) {
            supportList.setCaseMapping(remove ? IRCCaseMapping.RFC1459 :
                    IRCCaseMapping.fromISupportValue(value));
        } else if (param.equalsIgnoreCase(PARAM_NETWORK)) {
            supportList.setNetwork(remove ? null : value);
        }
    }

}
