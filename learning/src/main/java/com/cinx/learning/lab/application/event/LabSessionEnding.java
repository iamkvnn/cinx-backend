package com.cinx.learning.lab.application.event;

import java.time.Instant;

/** {@code LabSessionEnding} v1: a learner's session has {@code minutesLeft} (10, then 2) minutes left. */
public record LabSessionEnding(String userId, String sessionId, String lessonId, String courseId, String lessonTitle, int minutesLeft,
                               Instant expiresAt, Instant occurredAt) {
}
