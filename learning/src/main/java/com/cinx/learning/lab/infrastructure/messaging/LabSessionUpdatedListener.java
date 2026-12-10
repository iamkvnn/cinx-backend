package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.ILabSessionService;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.infrastructure.messaging.event.LabSessionUpdatedEvent;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessage;
import com.cinx.learning.shared.infrastructure.messaging.InboxMessageRepository;
import com.cinx.common.messaging.InboxGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/** {@code LabSessionUpdated} v1: the inbox row and the session's move commit together; a duplicate, or an update that does not go forward, is a no-op. */
@Component
@RequiredArgsConstructor
class LabSessionUpdatedListener {
    static final String QUEUE = "learning.lab-session.queue";

    private final InboxMessageRepository inboxRepository;
    private final ILabSessionService sessions;
    private final Clock clock;

    @RabbitListener(queues = QUEUE, containerFactory = "rabbitListenerContainerFactory")
    @Transactional
    public void consume(@Payload LabSessionUpdatedEvent event,
                        @Header(name = "eventId", required = false) String eventId,
                        @Header(name = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        String id = eventId != null && !eventId.isBlank() ? eventId : messageId;
        if (id == null || id.isBlank() || event.sessionId() == null || event.sessionId().isBlank()) {
            throw new AmqpRejectAndDontRequeueException("lab session update without eventId or sessionId");
        }
        LabSession.Status status;
        LabSession.Stage stage;
        LabSession.EndReason reason;
        try {
            status = LabSession.Status.valueOf(event.status());
            stage = event.stage() == null ? null : LabSession.Stage.valueOf(event.stage());
            reason = event.endReason() == null ? null : LabSession.EndReason.valueOf(event.endReason());
        } catch (IllegalArgumentException | NullPointerException malformed) {
            throw new AmqpRejectAndDontRequeueException("malformed lab session update for " + event.sessionId(), malformed);
        }
        if (!InboxGuard.claim(() -> inboxRepository.saveAndFlush(InboxMessage.builder().eventId(id).processedAt(LocalDateTime.now(clock)).build()))) {
            return;
        }
        sessions.onUpdated(event.sessionId(), status, stage, reason, event.detail(), event.startedAt(), event.expiresAt());
    }
}
