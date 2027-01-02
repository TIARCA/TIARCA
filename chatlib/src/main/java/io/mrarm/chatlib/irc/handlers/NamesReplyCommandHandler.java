package io.mrarm.chatlib.irc.handlers;

import io.mrarm.chatlib.NoSuchChannelException;
import io.mrarm.chatlib.dto.ModeList;
import io.mrarm.chatlib.dto.NickWithPrefix;
import io.mrarm.chatlib.irc.*;

import java.util.*;
import java.util.concurrent.ExecutionException;

public class NamesReplyCommandHandler implements CommandDisconnectHandler {

    public static final int RPL_NAMREPLY = 353;
    public static final int RPL_ENDOFNAMES = 366;

    private static final class Pending {
        final Map<UUID, ChannelData.Member> rows = new LinkedHashMap<>();
        final Map<UUID, ChannelData.Member> changes = new LinkedHashMap<>();
    }

    private final Map<String, Pending> channelNamesList = new HashMap<>();

    public void memberChanged(String channel, UUID id, ChannelData.Member member) {
        Pending pending = channelNamesList.get(channel.toLowerCase(Locale.ROOT));
        if (pending != null) pending.changes.put(id, member);
    }

    public void userLeft(UUID id) {
        for (Pending pending : channelNamesList.values()) pending.changes.put(id, null);
    }

    public void channelLeft(String channel) {
        channelNamesList.remove(channel.toLowerCase(Locale.ROOT));
    }

    @Override
    public Object[] getHandledCommands() {
        return new Object[] { RPL_NAMREPLY, RPL_ENDOFNAMES };
    }

    @Override
    public void handle(ServerConnectionData connection, MessagePrefix sender, String command,
                       List<String> params, Map<String, String> tags) throws InvalidMessageException {
        int numeric = CommandHandler.toNumeric(command);
        if (numeric == RPL_NAMREPLY) {
            int paramId = 1;
            String channelName = CommandHandler.getParamWithCheck(params, paramId);
            // if the first argument is '=' or '*' or '@', skip it as it's the channel type which we don't really care
            // about for now
            if (channelName.length() == 1 && (channelName.charAt(0) == '=' || channelName.charAt(0) == '*' ||
                    channelName.charAt(0) == '@'))
                channelName = CommandHandler.getParamWithCheck(params, ++paramId);

            try {
                connection.getJoinedChannelData(channelName);
            } catch (NoSuchChannelException ignored) {
                return;
            }
            Pending pending = channelNamesList.computeIfAbsent(channelName.toLowerCase(Locale.ROOT),
                    ignored -> new Pending());
            List<NickWithPrefix> nicksWithPrefixes = new ArrayList<>();
            List<String> uuidRequestList = new ArrayList<>();
            for (String rawNick : CommandHandler.getParamWithCheck(params, ++paramId).split(" ")) {
                if (rawNick.isEmpty()) continue;
                NickWithPrefix nickWithPrefix = connection.getNickPrefixParser().parse(connection, rawNick);
                nicksWithPrefixes.add(nickWithPrefix);
                uuidRequestList.add(nickWithPrefix.getNick());
            }
            Map<String, UUID> uuidResponse;
            try {
                uuidResponse = connection.getUserInfoApi().resolveUsers(uuidRequestList, null, null).get();
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException("Failed to resolve user list", e);
            }
            for (NickWithPrefix nickWithPrefix : nicksWithPrefixes) {
                UUID uuid = uuidResponse.get(nickWithPrefix.getNick());
                if (uuid == null)
                    continue;
                char[] prefixModes = null;
                if (nickWithPrefix.getNickPrefixes() != null) {
                    prefixModes = new char[nickWithPrefix.getNickPrefixes().length()];
                    int i = 0;
                    ServerSupportList s = connection.getSupportList();
                    for (char c : nickWithPrefix.getNickPrefixes())
                        prefixModes[i++] = s.getSupportedNickPrefixModes().get(s.getSupportedNickPrefixes().find(c));
                }
                pending.rows.put(uuid, new ChannelData.Member(uuid,
                        prefixModes != null ? new ModeList(String.valueOf(prefixModes)) : null,
                        nickWithPrefix.getNickPrefixes()));
            }
        } else if (numeric == RPL_ENDOFNAMES) {
            String channelName = CommandHandler.getParamWithCheck(params, 1);
            Pending pending = channelNamesList.remove(channelName.toLowerCase(Locale.ROOT));
            if (pending == null) pending = new Pending();
            // The live deltas win over earlier or later lines of the same snapshot.
            for (Map.Entry<UUID, ChannelData.Member> change : pending.changes.entrySet()) {
                if (change.getValue() == null) pending.rows.remove(change.getKey());
                else pending.rows.put(change.getKey(), change.getValue());
            }
            try {
                connection.getJoinedChannelData(channelName).setMembers(new ArrayList<>(pending.rows.values()));
            } catch (NoSuchChannelException e) {
                throw new InvalidMessageException("Invalid channel name", e);
            }
            List<UUID> ids = new ArrayList<>(pending.rows.keySet());
            try {
                Map<UUID, String> nicks = connection.getUserInfoApi()
                        .getUsersNicks(ids, null, null).get();
                if (nicks.size() == ids.size())
                    connection.getIdentityCache().replaceChannelMembers(channelName, nicks.values());
                else
                    connection.getIdentityCache().markMembershipIncomplete();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                connection.getIdentityCache().markMembershipIncomplete();
            } catch (ExecutionException e) {
                connection.getIdentityCache().markMembershipIncomplete();
            }
        }
    }

    @Override
    public void onDisconnected() {
        channelNamesList.clear();
    }
}
