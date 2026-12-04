package io.mrarm.chatlib.message;

import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;
import io.mrarm.chatlib.dto.MessageInfo;

import java.util.concurrent.Future;

public interface WritableMessageStorageApi extends MessageStorageApi {

    default Future<Boolean> updateOutgoingMessage(String channel, MessageInfo previous, MessageInfo replacement) {
        return new io.mrarm.chatlib.util.InstantFuture<>(false);
    }

    Future<Void> addMessage(String channelName, MessageInfo message, ResponseCallback<Void> callback,
                            ResponseErrorCallback errorCallback);


}
