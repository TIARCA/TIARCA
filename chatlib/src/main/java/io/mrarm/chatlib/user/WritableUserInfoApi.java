package io.mrarm.chatlib.user;

import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;

import java.util.UUID;
import java.util.Set;
import java.util.function.Function;
import java.util.concurrent.Future;

public interface WritableUserInfoApi extends UserInfoApi {

    Future<Void> setUserNick(UUID user, String newNick, ResponseCallback<Void> callback,
                             ResponseErrorCallback errorCallback);

    void setChannelLookup(Function<UUID, Set<String>> lookup);

    Future<Void> setUserAway(UUID user, boolean away, String message, ResponseCallback<Void> callback,
                             ResponseErrorCallback errorCallback);

    Future<Void> clearAllUsersAwayStates(ResponseCallback<Void> callback, ResponseErrorCallback errorCallback);

}
