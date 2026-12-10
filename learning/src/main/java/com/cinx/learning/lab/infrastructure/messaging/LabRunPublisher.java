package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.LabRuns;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.shared.infrastructure.messaging.OutboxEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/** {@code LabRunRequested} v1 through the outbox, so an attempt and its job commit together; a PROJECT and an ENVIRONMENT each have their own routing key and queue. */
@Component
@RequiredArgsConstructor
class LabRunPublisher implements LabRuns {
    static final String EXCHANGE = "learning.events.exchange";
    static final String ROUTING_KEY = "learning.lab.run.requested";
    static final String PROJECT_ROUTING_KEY = "learning.lab.project-run.requested";
    static final String ENVIRONMENT_ROUTING_KEY = "learning.lab.session-run.requested";

    private final OutboxEventPublisher outbox;

    @Override
    public void request(LabRunRequested run) {
        outbox.enqueue(UUID.randomUUID().toString(), "LabAttempt", run.attemptId(), "LabRunRequested", 1,
                EXCHANGE, routingKey(run), run, Map.of());
    }

    private static String routingKey(LabRunRequested run) {
        if (run.isEnvironment()) {
            return ENVIRONMENT_ROUTING_KEY;
        }
        return run.isProject() ? PROJECT_ROUTING_KEY : ROUTING_KEY;
    }
}
