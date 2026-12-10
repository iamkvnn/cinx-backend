package com.cinx.learning.catalog.infrastructure.messaging;

import com.cinx.learning.catalog.application.IBrandKitService;
import com.cinx.learning.catalog.application.command.BrandTemplateImportedCommand;
import com.cinx.learning.catalog.infrastructure.messaging.event.BrandTemplateImportCompletedEvent;
import com.cinx.learning.catalog.infrastructure.messaging.event.BrandTemplateImportFailedEvent;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessage;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDateTime;

/**
 * render.brand-template.import.completed and .failed (v1). The inbox row and the template change commit together, and a
 * duplicate eventId is a no-op.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class BrandTemplateEventListener {
    static final String QUEUE = "learning.brand-template.queue";

    private final ObjectMapper objectMapper;
    private final IBrandKitService brandKits;
    private final InboxMessageRepository inboxRepository;
    private final Clock clock;

    @RabbitListener(queues = QUEUE)
    @Transactional(rollbackFor = IOException.class)
    public void consume(Message message) throws IOException {
        String routingKey = message.getMessageProperties().getReceivedRoutingKey();
        byte[] body = message.getBody();
        switch (routingKey == null ? "" : routingKey) {
            case "render.brand-template.import.completed" -> {
                BrandTemplateImportCompletedEvent event = objectMapper.readValue(body, BrandTemplateImportCompletedEvent.class);
                if (firstSeen(message, event.templateId())) {
                    brandKits.templateImported(new BrandTemplateImportedCommand(event.templateId(), event.aspect(), event.layouts(),
                            event.mapping(), event.theme(), event.replacedFonts(), event.warnings()));
                }
            }
            case "render.brand-template.import.failed" -> {
                BrandTemplateImportFailedEvent event = objectMapper.readValue(body, BrandTemplateImportFailedEvent.class);
                if (firstSeen(message, event.templateId())) {
                    brandKits.templateImportFailed(event.templateId(), event.code());
                }
            }
            default -> log.warn("Ignored unsupported brand template routing key: {}", routingKey);
        }
    }

    /** False for an event already applied; a result with no eventId or templateId has nothing to deduplicate and goes to the DLQ. */
    private boolean firstSeen(Message message, String templateId) {
        Object header = message.getMessageProperties().getHeader("eventId");
        String id = header != null && !header.toString().isBlank() ? header.toString() : message.getMessageProperties().getMessageId();
        if (id == null || id.isBlank() || templateId == null || templateId.isBlank()) {
            throw new AmqpRejectAndDontRequeueException("brand template result without eventId or templateId");
        }
        if (inboxRepository.existsById(id)) {
            return false;
        }
        // two deliveries racing here fail on the key, roll back and retry into the check above
        inboxRepository.saveAndFlush(InboxMessage.builder().eventId(id).processedAt(LocalDateTime.now(clock)).build());
        return true;
    }
}
