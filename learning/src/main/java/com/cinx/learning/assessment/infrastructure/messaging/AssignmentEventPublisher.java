package com.cinx.learning.assessment.infrastructure.messaging;

import com.cinx.learning.assessment.application.AssignmentEvents;
import com.cinx.learning.assessment.application.event.AssignmentSubmissionCreatedEvent;
import com.cinx.learning.shared.infrastructure.messaging.OutboxEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AssignmentEventPublisher implements AssignmentEvents {
    private static final String EXCHANGE = "learning.events.exchange";

    private final OutboxEventPublisher outboxEventPublisher;

    @Override
    public void publishSubmissionCreated(AssignmentSubmissionCreatedEvent event) {
        outboxEventPublisher.enqueue(event.getEventId(), "AssignmentSubmission", event.getSubmissionId(),
                "AssignmentSubmissionCreated", EXCHANGE, "assignment.submission.created", event);
    }
}
