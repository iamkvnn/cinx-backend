package com.cinx.learning.assessment.application.event;

import lombok.Builder;
import lombok.Data;

import java.time.Instant;

/** assignment.submission.created: a learner sent an assignment; no learner identity, the assistant needs none. */
@Data
@Builder
public class AssignmentSubmissionCreatedEvent {
    private String eventId;
    private String submissionId;
    private String assignmentId;
    private String lessonId;
    private String courseId;
    private Instant occurredAt;
}
