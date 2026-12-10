package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

import static com.cinx.notification.notification.infrastructure.messaging.consumer.AckingConsumer.Outcome.PROCESSED;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuthNotificationListener {

    private final INotificationDispatchService dispatchService;
    private final IdempotencyService idempotencyService;

    @RabbitListener(queues = "notification.auth.queue", ackMode = "MANUAL",
            containerFactory = "rabbitListenerContainerFactory")
    public void handleAuthEvent(Map<String, Object> payload, Channel channel,
                                @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                @Header(AmqpHeaders.RECEIVED_ROUTING_KEY) String routingKey,
                                @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received auth event, routingKey={}", routingKey);
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "auth event, routingKey=" + routingKey, () -> {
            if (!isEmailPayload(payload)) {
                log.debug("Ignoring auth event without an email delivery contract, routingKey={}", routingKey);
                return PROCESSED;
            }
            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("EMAIL"))
                    .emailPayload(payload)
                    .build();
            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    private boolean isEmailPayload(Map<String, Object> payload) {
        return payload.get("to") != null && payload.get("subject") != null && payload.get("body") != null;
    }

}
