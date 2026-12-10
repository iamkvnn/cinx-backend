package com.cinx.learning.lab.application.event;

import java.time.Instant;

/** {@code LabReviewDecided} v1: an admin approved or rejected a ROOT release; {@code reason} only on a rejection. */
public record LabReviewDecided(String instructorId, String lessonId, String courseId, String lessonTitle, String releaseId, String decision,
                               String reason, Instant occurredAt) {
}
