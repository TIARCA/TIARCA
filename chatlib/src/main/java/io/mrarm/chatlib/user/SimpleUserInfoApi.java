package io.mrarm.chatlib.user;

import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;
import io.mrarm.chatlib.util.SimpleRequestExecutor;

import java.util.*;
import java.util.concurrent.Future;

public class SimpleUserInfoApi implements WritableUserInfoApi {

    protected HashMap<UUID, UserInfo> uuidToUserInfo = new HashMap<>();
    protected HashMap<String, UserInfo> nickToUserInfo = new HashMap<>();

    private final List<UserNickChangeListener> nickChangeListeners = new ArrayList<>();
    private volatile java.util.function.Function<UUID, Set<String>> channels = id -> Collections.emptySet();

    @Override
    public void setChannelLookup(java.util.function.Function<UUID, Set<String>> lookup) {
        channels = Objects.requireNonNull(lookup);
    }

    private UserInfo resolve(String nick) {
        return nickToUserInfo.computeIfAbsent(nick.toLowerCase(Locale.ROOT), key -> {
            UserInfo info = new UserInfo(UUID.randomUUID(), nick);
            uuidToUserInfo.put(info.getUUID(), info);
            return info;
        });
    }

    private UserInfo snapshot(UUID id) {
        UserInfo copy;
        synchronized (this) {
            copy = new UserInfo(uuidToUserInfo.get(id));
        }
        // Query the roster outside the user monitor: no user→channel lock nesting.
        copy.setChannels(channels.apply(id));
        return copy;
    }

    @Override
    public Future<List<String>> findUsers(String query, ResponseCallback<List<String>> callback,
                                          ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                List<String> ret = new ArrayList<>();
                for (UserInfo userInfo : uuidToUserInfo.values()) {
                    String nick = userInfo.getCurrentNick();
                    if (nick.regionMatches(true, 0, query, 0, query.length()))
                        ret.add(nick);
                }
                return ret;
            }
        }, callback, errorCallback);
    }

    @Override
    public Future<UserInfo> getUser(UUID uuid, ResponseCallback<UserInfo> callback,
                                    ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> snapshot(uuid), callback, errorCallback);
    }

    @Override
    public Future<UserInfo> getUser(String nick, String user, String host, ResponseCallback<UserInfo> callback,
                                    ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            UUID id;
            synchronized (this) {
                id = resolve(nick).getUUID();
            }
            return snapshot(id);
        }, callback, errorCallback);
    }

    @Override
    public Future<UUID> resolveUser(String nick, String user, String host, ResponseCallback<UUID> callback,
                                    ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                return resolve(nick).getUUID();
            }
        }, callback, errorCallback);
    }

    @Override
    public Future<Map<String, UUID>> resolveUsers(List<String> nicks, ResponseCallback<Map<String, UUID>> callback,
                                                  ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                Map<String, UUID> ret = new HashMap<>();
                for (String nick : nicks) {
                    ret.put(nick, resolve(nick).getUUID());
                }
                return ret;
            }
        }, callback, errorCallback);
    }

    @Override
    public Future<Map<UUID, String>> getUsersNicks(List<UUID> uuids, ResponseCallback<Map<UUID, String>> callback,
                                                   ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                Map<UUID, String> ret = new HashMap<>();
                for (UUID uuid : uuids) {
                    UserInfo userInfo = uuidToUserInfo.get(uuid);
                    if (userInfo == null)
                        continue;
                    ret.put(uuid, userInfo.getCurrentNick());
                }
                return ret;
            }
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> subscribeNickChanges(UserNickChangeListener listener, ResponseCallback<Void> callback,
                                             ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                nickChangeListeners.add(listener);
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> unsubscribeNickChanges(UserNickChangeListener listener, ResponseCallback<Void> callback,
                                               ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                nickChangeListeners.remove(listener);
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> setUserNick(UUID user, String newNick, ResponseCallback<Void> callback,
                                    ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            String oldNick;
            List<UserNickChangeListener> listeners;
            synchronized (this) {
                UserInfo userInfo = uuidToUserInfo.get(user);
                oldNick = userInfo.getCurrentNick();
                userInfo.setCurrentNick(newNick);
                String oldKey = oldNick.toLowerCase(Locale.ROOT);
                if (nickToUserInfo.get(oldKey) == userInfo) {
                    nickToUserInfo.remove(oldKey);
                    nickToUserInfo.put(newNick.toLowerCase(Locale.ROOT), userInfo);
                }
                listeners = new ArrayList<>(nickChangeListeners);
            }
            if (!listeners.isEmpty()) {
                UserInfo info = snapshot(user);
                for (UserNickChangeListener listener : listeners)
                    listener.onNickChanged(info, oldNick, newNick);
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> setUserAway(UUID user, boolean away, String message, ResponseCallback<Void> callback,
                                    ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                UserInfo userInfo = uuidToUserInfo.get(user);
                userInfo.setAway(away, message);
            }
            return null;
        }, callback, errorCallback);
    }

    @Override
    public Future<Void> clearAllUsersAwayStates(ResponseCallback<Void> callback,
                                                ResponseErrorCallback errorCallback) {
        return SimpleRequestExecutor.run(() -> {
            synchronized (SimpleUserInfoApi.this) {
                for (UserInfo userInfo : uuidToUserInfo.values())
                    userInfo.setAway(false, null);
            }
            return null;
        }, callback, errorCallback);
    }

}
