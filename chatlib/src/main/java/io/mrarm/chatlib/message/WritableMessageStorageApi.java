package io.mrarm.chatlib.message;

import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;
import io.mrarm.chatlib.dto.MessageInfo;

import java.util.concurrent.Future;
import java.util.List;
import java.util.concurrent.ExecutionException;

public interface WritableMessageStorageApi extends MessageStorageApi {

    final class Write {
        public final String channel;
        public final MessageInfo message;
        public Write(String channel, MessageInfo message) { this.channel=channel; this.message=message; }
    }

    /** Compatibility fallback preserves the original sequential write behaviour. */
    default Future<Void> addMessages(List<Write> messages) {
        try {
            for (Write write : messages) addMessageImmediate(write.channel,write.message,null,null).get();
            return new io.mrarm.chatlib.util.InstantFuture<>((Void)null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new io.mrarm.chatlib.util.InstantFuture<>(null,e);
        } catch (ExecutionException e) {
            return new io.mrarm.chatlib.util.InstantFuture<>(null,e.getCause());
        }
    }

    default Future<Boolean> updateOutgoingMessage(String channel, MessageInfo previous, MessageInfo replacement) {
        return new io.mrarm.chatlib.util.InstantFuture<>(false);
    }

    Future<Void> addMessage(String channelName, MessageInfo message, ResponseCallback<Void> callback,
                            ResponseErrorCallback errorCallback);

    /** A caller that waits for the result must not wait for a batching window. */
    default Future<Void> addMessageImmediate(String channelName, MessageInfo message,
            ResponseCallback<Void> callback, ResponseErrorCallback errorCallback) {
        return addMessage(channelName,message,callback,errorCallback);
    }


}
