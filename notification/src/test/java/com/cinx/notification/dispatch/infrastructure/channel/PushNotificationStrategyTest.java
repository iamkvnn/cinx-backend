package com.cinx.notification.dispatch.infrastructure.channel;

import com.cinx.notification.dispatch.application.PushNotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class PushNotificationStrategyTest {
    @Mock PushNotificationService pushService;

    @Test
    void allRecipientsGoToThePushServiceInOneCall() {
        PushNotificationStrategy strategy = new PushNotificationStrategy(pushService);

        strategy.send(Map.of("userIds", List.of("u1", "u2"), "title", "T", "message", "M", "data", Map.of("k", 1)));

        verify(pushService).sendPushNotificationToUsers(List.of("u1", "u2"), "T", "M", Map.of("k", "1"));
    }
}
