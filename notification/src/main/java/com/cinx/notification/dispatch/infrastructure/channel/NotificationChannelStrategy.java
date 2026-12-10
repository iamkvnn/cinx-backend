package com.cinx.notification.dispatch.infrastructure.channel;

import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;

import java.util.Map;

public interface NotificationChannelStrategy {
    
    /**
     * Sends a notification based on event payload.
     * @param payload a map containing context data (like userId, email, pushToken, title, message, body)
     */
    void send(Map<String, Object> payload);
    
    /** This channel's part of a dispatch context; null when the context carries none. */
    Map<String, Object> payloadOf(NotificationContext context);

    String getChannelName();
}
