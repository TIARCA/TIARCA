package io.mrarm.chatlib;

import io.mrarm.chatlib.dto.StatusMessageInfo;

public interface StatusMessageListener {

    void onStatusMessage(StatusMessageInfo message);

    /** In-place local diagnostic update; not a new IRC event. */
    default void onStatusMessageChanged(StatusMessageInfo message) { }

}
