package com.cinx.notification.auth.infrastructure.messaging;

import com.cinx.notification.auth.application.AuthMailCodeService;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/** Consumes `auth.mail.code-requested`; the payload's eventId is the inbox key, so a duplicate is a no-op. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthMailCodeListener {

    static final String QUEUE = "notification.auth-mail.queue";

    private final AuthMailCodeService service;
    private final IdempotencyService idempotencyService;

    @RabbitListener(queues = QUEUE, ackMode = "MANUAL")
    public void handle(AuthMailCodeRequestedEvent event, Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long tag) {
        try {
            if (event.eventId() == null || event.eventId().isBlank()) {
                throw new IllegalStateException("Auth mail code event missing eventId");
            }
            if (idempotencyService.isProcessed(event.eventId())) {
                log.info("Duplicate auth mail code event ignored, eventId={}", event.eventId());
                channel.basicAck(tag, false);
                return;
            }
            service.send(event);
            idempotencyService.markSuccess(event.eventId());
            channel.basicAck(tag, false);
        } catch (Exception e) {
            // the message is not logged: it carries the code
            log.error("Error processing auth mail code event, eventId={}, cause={}", event.eventId(), e.getClass().getSimpleName());
            nack(channel, tag);
        }
    }

    private void nack(Channel channel, long tag) {
        try {
            channel.basicNack(tag, false, false);
        } catch (Exception ex) {
            log.error("Error nacking message", ex);
        }
    }
}
