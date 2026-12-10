package com.cinx.learning.assessment.application;

import com.cinx.learning.assessment.application.event.AssignmentSubmissionCreatedEvent;

public interface AssignmentEvents {
    void publishSubmissionCreated(AssignmentSubmissionCreatedEvent event);
}
