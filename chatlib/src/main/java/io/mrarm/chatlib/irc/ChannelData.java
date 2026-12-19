package io.mrarm.chatlib.irc;

import java.util.*;
import java.util.concurrent.ExecutionException;

import io.mrarm.chatlib.ChannelInfoListener;
import io.mrarm.chatlib.dto.*;
import io.mrarm.chatlib.irc.cap.Capability;

public class ChannelData {

    private ServerConnectionData connection;
    private String name;
    private String topic;
    private MessageSenderInfo topicSetBy;
    private Date topicSetOn;
    private final Map<UUID, Member> members = new LinkedHashMap<>();
    private final Object membersLock = new Object();
    private final List<ChannelInfoListener> infoListeners = new ArrayList<>();
    private Map<Character, Set<String>> modesList;
    private Map<Character, String> modesValueExactUnset;
    private Map<Character, String> modesValue;
    private ModeList modesFlag;

    public ChannelData(ServerConnectionData connection, String name) {
        this.connection = connection;
        this.name = name;
    }

    public void loadFromStoredData() {
        ChannelDataStorage storage = connection.getChannelDataStorage();
        if (storage == null)
            return;
        try {
            ChannelDataStorage.StoredData data = storage.getOrCreateChannelData(getName()).get();
            if (data != null)
                loadFromStoredData(data);
        } catch (InterruptedException | ExecutionException ignored) {
        }
    }

    public void loadFromStoredData(ChannelDataStorage.StoredData data) {
        topic = data.getTopic();
        topicSetOn = data.getTopicSetOn();
        topicSetBy = data.getTopicSetBy();
    }

    public String getName() {
        synchronized (this) {
            return name;
        }
    }

    public void setName(String name) {
        synchronized (this) {
            this.name = name;
        }
    }

    public synchronized String getTopic() {
        return topic;
    }

    public synchronized MessageSenderInfo getTopicSetBy() {
        return topicSetBy;
    }

    public synchronized Date getTopicSetOn() {
        return topicSetOn;
    }

    public void setTopic(String topic, MessageSenderInfo setBy, Date setOn) {
        synchronized (this) {
            this.topic = topic;
            this.topicSetBy = setBy;
            this.topicSetOn = setOn;
        }
        ChannelDataStorage storage = connection.getChannelDataStorage();
        if (storage != null) {
            synchronized (this) {
                topic = this.topic;
                setBy = this.topicSetBy;
                setOn = this.topicSetOn;
            }
            storage.updateTopic(getName(), topic, setBy, setOn);
        }
        callTopicChanged();
    }

    public void callTopicChanged() {
        if (infoListeners.size() > 0) {
            String topic;
            MessageSenderInfo topicSetBy;
            Date topicSetOn;
            synchronized (this) {
                topic = this.topic;
                topicSetBy = this.topicSetBy;
                topicSetOn = this.topicSetOn;
            }
            synchronized (infoListeners) {
                for (ChannelInfoListener listener : infoListeners)
                    listener.onTopicChanged(topic, topicSetBy, topicSetOn);
            }
        }
    }

    public List<Member> getMembers() {
        synchronized (membersLock) {
            return new ArrayList<>(members.values());
        }
    }

    /** Thread-safe count of the currently cached IRC channel members. */
    public int getMemberCount() {
        synchronized (membersLock) {
            return members.size();
        }
    }

    /** Bounded copy for read-only scripting snapshots, never returns live list. */
    public List<Member> getMemberSnapshot(int limit) {
        synchronized (membersLock) {
            List<Member> result = new ArrayList<>(Math.min(members.size(), Math.max(0, limit)));
            for (Member member : members.values()) {
                if (result.size() >= limit) break;
                result.add(member);
            }
            return result;
        }
    }

    public List<NickWithPrefix> getMembersAsNickPrefixList() {
        synchronized (membersLock) {
            List<NickWithPrefix> list = new ArrayList<>();
            List<UUID> nickRequestList = new ArrayList<>();
            for (Member member : members.values())
                nickRequestList.add(member.getUserUUID());
            Map<UUID, String> nicks;
            try {
                nicks = connection.getUserInfoApi().getUsersNicks(nickRequestList, null, null).get();
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException("Failed to retrieve channel nick list", e);
            }
            for (Member member : members.values())
                list.add(new NickWithPrefix(nicks.get(member.getUserUUID()), member.getNickPrefixes()));
            return list;
        }
    }

    public void callMemberListChanged() {
        if (infoListeners.size() > 0) {
            List<NickWithPrefix> nickWithPrefixList = getMembersAsNickPrefixList();
            synchronized (infoListeners) {
                for (ChannelInfoListener listener : infoListeners)
                    listener.onMemberListChanged(nickWithPrefixList);
            }
        }
    }

    public void addMember(Member member) {
        synchronized (membersLock) {
            // Duplicate JOIN or a JOIN already included in NAMES must not
            // append a second row or erase the existing member's modes.
            if (members.containsKey(member.getUserUUID())) return;
            members.put(member.getUserUUID(), member);
        }
        connection.getNamesHandler().memberChanged(name, member.getUserUUID(), member);
        callMemberListChanged();
    }

    public void removeMember(Member member) {
        removeMember(member.getUserUUID());
    }

    public void removeMember(UUID id) {
        connection.getNamesHandler().memberChanged(name, id, null);
        synchronized (membersLock) {
            if (members.remove(id) == null) return;
        }
        callMemberListChanged();
    }

    public Member getMember(UUID userUUID) {
        synchronized (membersLock) {
            return members.get(userUUID);
        }
    }

    public void setMembers(List<Member> members) {
        synchronized (membersLock) {
            // NAMES is an authoritative snapshot; keep only the latest row
            // for each UUID, while preserving the original roster order.
            Map<UUID, Member> unique = new LinkedHashMap<>();
            for (Member member : members)
                unique.put(member.getUserUUID(), member);
            this.members.clear();
            this.members.putAll(unique);
        }
        callMemberListChanged();
    }

    public void setMemberModeList(Member member, ModeList modeList) {
        synchronized (membersLock) {
            member.modeList = modeList;
        }
    }

    public void setMemberNickPrefixes(Member member, NickPrefixList prefixes) {
        synchronized (membersLock) {
            member.nickPrefixes = prefixes;
        }
        callMemberListChanged();
    }

    public ModeList getFlagModes() {
        synchronized (this) {
            return modesFlag;
        }
    }

    public boolean getFlagMode(char flag) {
        synchronized (this) {
            if (modesFlag == null)
                return false;
            return modesFlag.contains(flag);
        }
    }

    public void setFlagMode(char flag, boolean set) {
        synchronized (this) {
            if (modesFlag == null) {
                if (set)
                    modesFlag = new ModeList(String.valueOf(flag));
                return;
            }
            int iof = modesFlag.find(flag);
            if ((iof != -1) == set)
                return;
            String str = modesFlag.toString();
            if (set)
                modesFlag = new ModeList(str + flag);
            else
                modesFlag = new ModeList(str.substring(0, iof) + str.substring(iof + 1));
        }
    }

    /**
     * Bounded snapshot of locally observed public channel modes. This is not
     * proof of a complete IRC list (no new server request). Never returns keys
     * or other potentially secret value-mode parameters.
     */
    public synchronized List<String[]> snapshotObservedModes(int maxRows, int maxBytes) {
        List<String[]> rows = new ArrayList<>();
        int remaining = Math.max(0, Math.min(maxBytes, 4096));
        int limit = Math.max(0, Math.min(maxRows, 128));
        if (modesFlag != null) {
            for (char flag : modesFlag.toString().toCharArray()) {
                if (rows.size() >= limit || remaining < 32) return rows;
                rows.add(new String[]{"+" + flag, "", "FLAG"});
                remaining -= 32;
            }
        }
        if (modesList != null) {
            for (Map.Entry<Character, Set<String>> entry : modesList.entrySet()) {
                for (String value : entry.getValue()) {
                    if (value == null) continue;
                    int bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                    if (bytes > 512) continue;
                    if (rows.size() >= limit || remaining < bytes + 32) return rows;
                    if (entry.getKey() == 'k') continue;
                    rows.add(new String[]{"+" + entry.getKey(), value, "LIST"});
                    remaining -= bytes + 32;
                }
            }
        }
        if (modesValueExactUnset != null) {
            for (char flag : modesValueExactUnset.keySet()) {
                if (rows.size() >= limit || remaining < 32) return rows;
                rows.add(new String[]{"+" + flag, "", "redacted"});
                remaining -= 32;
            }
        }
        if (modesValue != null) {
            for (char flag : modesValue.keySet()) {
                if (rows.size() >= limit || remaining < 32) return rows;
                // Only expose a known nonsecret numeric channel limit.
                String value = modesValue.get(flag);
                boolean safe = flag == 'l' && value != null && value.matches("[0-9]{1,10}");
                rows.add(new String[]{"+" + flag, safe ? value : "", safe ? "VALUE" : "redacted"});
                remaining -= 32;
            }
        }
        return rows;
    }

    public Map<Character, Set<String>> getListModes() {
        synchronized (this) {
            return modesList;
        }
    }

    public void addListMode(char flag, String val) {
        synchronized (this) {
            if (modesList == null)
                modesList = new HashMap<>();
            if (!modesList.containsKey(flag))
                modesList.put(flag, new HashSet<>());
            modesList.get(flag).add(val);
        }
    }

    public void removeListMode(char flag, String val) {
        synchronized (this) {
            if (modesList == null)
                return;
            Set<String> s = modesList.get(flag);
            if (s != null) {
                s.remove(val);
                if (s.size() == 0)
                    modesList.remove(flag);
            }
        }
    }

    public void setValueExactUnsetMode(char flag, String val) {
        synchronized (this) {
            if (modesValueExactUnset == null)
                modesValueExactUnset = new HashMap<>();
            modesValueExactUnset.put(flag, val);
        }
    }

    public void removeValueExactUnsetMode(char flag) {
        synchronized (this) {
            if (modesValueExactUnset == null)
                return;
            modesValueExactUnset.remove(flag);
        }
    }

    public void setValueMode(char flag, String val) {
        synchronized (this) {
            if (modesValue == null)
                modesValue = new HashMap<>();
            modesValue.put(flag, val);
        }
    }

    public void removeValueMode(char flag) {
        synchronized (this) {
            if (modesValue == null)
                return;
            modesValue.remove(flag);
        }
    }

    public void addMessage(MessageInfo message) {
        if (!connection.getMessageFilterList().filterMessage(connection, name, message))
            return;
        try {
            connection.getMessageStorageApi().addMessageImmediate(name, message, null, null).get();
        } catch (ExecutionException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    public void addMessage(MessageInfo.Builder message, Map<String, String> tags) {
        addMessage(buildMessage(message, tags));
    }

    /** Prepare a filtered channel event for an explicit multi-channel write. */
    public void collectMessage(MessageInfo.Builder builder, Map<String, String> tags,
            List<io.mrarm.chatlib.message.WritableMessageStorageApi.Write> writes) {
        MessageInfo message=buildMessage(builder,tags);
        if(connection.getMessageFilterList().filterMessage(connection,name,message))
            writes.add(new io.mrarm.chatlib.message.WritableMessageStorageApi.Write(name,message));
    }

    public void addChatMessage(MessageInfo.Builder builder, Map<String, String> tags,
                               String rawTarget, MessageInfo.DeliveryState localState, String error) {
        MessageInfo message = buildMessage(builder, tags);
        if (localState != MessageInfo.DeliveryState.NONE) {
            connection.getOutgoingMessages().addLocal(this, rawTarget, message, localState, error);
            return;
        }
        boolean self = message.getSender() != null && message.getSender().getNick() != null &&
                message.getSender().getNick().equalsIgnoreCase(connection.getUserNick());
        if (self && (tags == null || !tags.containsKey("batch")) &&
                connection.getOutgoingMessages().confirm(this, rawTarget, message)) return;
        addMessage(message);
    }

    private MessageInfo buildMessage(MessageInfo.Builder message, Map<String, String> tags) {
        if (tags != null) {
            message.setIrcMessageId(tags.get("msgid"));
            message.setReplyToIrcMessageId(tags.get("+reply"));
            for (Capability cap : connection.getCapabilityManager().getEnabledCapabilities())
                cap.processMessage(message, tags);
        }
        return message.build();
    }

    public void subscribeInfo(ChannelInfoListener listener) {
        synchronized (infoListeners) {
            infoListeners.add(listener);
        }
    }

    public void unsubscribeInfo(ChannelInfoListener listener) {
        synchronized (infoListeners) {
            infoListeners.remove(listener);
        }
    }

    public static class Member {

        private UUID userUUID;
        private ModeList modeList;
        private NickPrefixList nickPrefixes;

        public Member(UUID userUUID, ModeList modeList, NickPrefixList nickPrefixes) {
            this.userUUID = userUUID;
            this.modeList = modeList;
            this.nickPrefixes = nickPrefixes;
        }

        public UUID getUserUUID() {
            return userUUID;
        }

        public ModeList getModeList() {
            return modeList;
        }

        public NickPrefixList getNickPrefixes() {
            return nickPrefixes;
        }

    }

}
