package com.cinx.auth.shared.infrastructure.messaging;
import com.cinx.common.messaging.AbstractOutboxRelay;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OutboxRelay extends AbstractOutboxRelay<OutboxMessage> {
    private final MailCodeOutboxRedactor redactor;

    public OutboxRelay(OutboxMessageRepository outboxRepository,
                       RabbitTemplate rabbitTemplate,
                       ObjectMapper objectMapper,
                       MailCodeOutboxRedactor redactor) {
        super(outboxRepository, rabbitTemplate, objectMapper);
        this.redactor = redactor;
    }

    @Scheduled(fixedDelayString = "${app.outbox.relay-delay-ms:5000}")
    @Transactional
    public void relay() {
        publishPending();
        redactor.redactPublished();
    }
}
