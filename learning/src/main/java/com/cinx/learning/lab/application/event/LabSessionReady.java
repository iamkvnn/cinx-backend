package com.cinx.learning.lab.application.event;

import java.time.Instant;

/** {@code LabSessionReady} v1: a learner's machine came up after they waited in the queue. */
public record LabSessionReady(String userId, String sessionId, String lessonId, String courseId, String lessonTitle, Instant expiresAt,
                              Instant occurredAt) {
}
