package com.cinx.learning.lab.infrastructure.messaging;

import com.cinx.learning.lab.application.LabNotifications;
import com.cinx.learning.lab.application.event.LabReviewDecided;
import com.cinx.learning.lab.application.event.LabSessionEnding;
import com.cinx.learning.lab.application.event.LabSessionReady;
import com.cinx.learning.shared.infrastructure.messaging.OutboxEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** The three lab notification events of {@code cinx-events.yaml}, on {@code learning.events.exchange} through the outbox. */
@Component
@RequiredArgsConstructor
class LabNotificationPublisher implements LabNotifications {
    static final String EXCHANGE = "learning.events.exchange";
    static final String READY_KEY = "learning.lab.session.ready";
    static final String ENDING_KEY = "learning.lab.session.ending";
    static final String DECIDED_KEY = "learning.lab.review.decided";

    private final OutboxEventPublisher outbox;

    @Override
    public void sessionReady(LabSessionReady event) {
        outbox.enqueue("lab-session-ready:" + event.sessionId(), "LabSession", event.sessionId(), "LabSessionReady", 1, EXCHANGE, READY_KEY,
                event, Map.of());
    }

    @Override
    public void sessionEnding(LabSessionEnding event) {
        outbox.enqueue("lab-session-ending:" + event.sessionId() + ":" + event.minutesLeft(), "LabSession", event.sessionId(), "LabSessionEnding", 1,
                EXCHANGE, ENDING_KEY, event, Map.of());
    }

    @Override
    public void reviewDecided(LabReviewDecided event) {
        outbox.enqueue("lab-review-decided:" + event.releaseId() + ":" + event.decision(), "LabRelease", event.releaseId(), "LabReviewDecided", 1,
                EXCHANGE, DECIDED_KEY, event, Map.of());
    }
}
