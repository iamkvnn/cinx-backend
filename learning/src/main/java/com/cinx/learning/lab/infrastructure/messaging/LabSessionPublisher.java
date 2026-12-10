package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.LabSessionEvents;
import com.cinx.learning.lab.application.event.LabSessionRequested;
import com.cinx.learning.shared.infrastructure.messaging.OutboxEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/** {@code LabSessionRequested} v1 through the outbox, so a session's change and its START or STOP commit together. */
@Component
@RequiredArgsConstructor
class LabSessionPublisher implements LabSessionEvents {
    static final String EXCHANGE = "learning.events.exchange";
    static final String ROUTING_KEY = "learning.lab.session.requested";

    private final OutboxEventPublisher outbox;

    @Override
    public void request(LabSessionRequested request) {
        outbox.enqueue(UUID.randomUUID().toString(), "LabSession", request.sessionId(), "LabSessionRequested", 1,
                EXCHANGE, ROUTING_KEY, request, Map.of());
    }
}
