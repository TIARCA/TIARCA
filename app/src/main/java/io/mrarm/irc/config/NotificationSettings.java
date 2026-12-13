package io.mrarm.irc.config;

public class NotificationSettings {

    public volatile boolean enabled = true;

    public volatile boolean mentionFormatting = true;

    public volatile boolean noNotification = false;

    public volatile int priority = 0;

    public volatile boolean lightEnabled = true;
    public volatile int light = 0;

    public volatile boolean vibrationEnabled = true;
    public volatile int vibrationDuration = 0;

    public volatile boolean soundEnabled = true;
    public volatile String soundUri;

    public volatile String notificationChannelId;

}
