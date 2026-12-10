package com.cinx.notification.dispatch.application;

import com.cinx.notification.notification.application.INotificationService;
import com.cinx.notification.device.application.IDeviceTokenService;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class PushNotificationService {
    private static final int MULTICAST_LIMIT = 500;

    private final INotificationService notificationService;
    private final IDeviceTokenService deviceTokenService;

    public void sendPushNotificationToUser(String userId, String title, String body) {
        sendPushNotificationToUser(userId, title, body, Map.of());
    }

    public void sendPushNotificationToUser(String userId, String title, String body, Map<String, String> data) {
        sendPushNotificationToUsers(List.of(userId), title, body, data);
    }

    /** Reads the tokens of every recipient in one query and sends them in multicasts of at most 500 tokens, the FCM limit. */
    public void sendPushNotificationToUsers(Collection<String> userIds, String title, String body, Map<String, String> data) {
        try {
            List<String> tokens = deviceTokenService.findTokens(userIds);
            if (tokens.isEmpty()) {
                log.info("Users {} have no FCM tokens registered. Skipping push notification.", userIds);
                return;
            }
            Notification notification = Notification.builder()
                    .setTitle(title)
                    .setBody(body)
                    .build();
            for (int from = 0; from < tokens.size(); from += MULTICAST_LIMIT) {
                MulticastMessage message = MulticastMessage.builder()
                        .addAllTokens(tokens.subList(from, Math.min(from + MULTICAST_LIMIT, tokens.size())))
                        .setNotification(notification)
                        .putData("click_action", "NOTIFICATION_CLICK") // Adjust based on your frontend
                        .putAllData(data == null ? Map.of() : data)
                        .build();
                FirebaseMessaging.getInstance().sendEachForMulticastAsync(message);
            }
            log.info("Sent push notification to users {}, total tokens: {}", userIds, tokens.size());
        } catch (Exception e) {
            log.error("Failed to send push notification to users {}: {}", userIds, e.getMessage());
        }
    }
}
