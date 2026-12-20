package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.common.dto.ApiResponse;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.dispatch.application.NotificationFormatter;
import com.cinx.notification.notification.infrastructure.client.UserClient;
import com.cinx.notification.notification.infrastructure.client.dto.user.UserDto;
import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import com.cinx.notification.notification.infrastructure.messaging.event.payment.PaymentEvent;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentNotificationListenerTest {
    @Mock UserClient userClient;
    @Mock INotificationDispatchService dispatchService;
    @Mock IdempotencyService idempotencyService;
    @Mock Channel channel;
    PaymentNotificationListener listener;

    @BeforeEach
    void setUp() {
        listener = new PaymentNotificationListener(userClient, dispatchService, idempotencyService, new NotificationFormatter());
    }

    @Tag("TC-COM-05-06")
    @Tag("TC-NOTI-06-01")
    @Test
    void aPaidOrderSendsAnEmailAndAnInAppNotificationToTheBuyer() throws Exception {
        when(userClient.getUserById("user-1"))
                .thenReturn(ApiResponse.success("ok", new UserDto("user-1", "Lan", "lan@example.com")));

        listener.handlePaymentSuccess(
                new PaymentEvent("order-1", "user-1", new BigDecimal("150000"), null),
                channel, 7L, "message-1");

        ArgumentCaptor<NotificationContext> sent = ArgumentCaptor.forClass(NotificationContext.class);
        verify(dispatchService).dispatch(sent.capture());
        NotificationContext ctx = sent.getValue();
        assertThat(ctx.channels()).containsExactly("EMAIL", "IN_APP");
        assertThat(ctx.emailPayload()).containsEntry("to", "lan@example.com");
        assertThat((String) ctx.emailPayload().get("body")).contains("order-1").contains("150,000.00 VND");
        assertThat(ctx.inAppPayload()).containsEntry("userIds", List.of("user-1"));
        verify(idempotencyService).markSuccess("message-1");
        verify(channel).basicAck(7L, false);
    }

    @Tag("TC-COM-05-06")
    @Test
    void aFailedUserLookupIsNackedWithoutRequeueAndNothingIsSent() throws Exception {
        when(userClient.getUserById("user-1")).thenReturn(ApiResponse.success("ok", null));

        listener.handlePaymentSuccess(
                new PaymentEvent("order-1", "user-1", new BigDecimal("150000"), null),
                channel, 7L, "message-1");

        verify(dispatchService, never()).dispatch(any());
        verify(idempotencyService, never()).markSuccess("message-1");
        verify(channel).basicNack(7L, false, false);
    }
}
