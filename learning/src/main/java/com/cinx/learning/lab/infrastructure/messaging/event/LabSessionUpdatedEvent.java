package com.cinx.learning.lab.infrastructure.messaging.event;

import java.time.Instant;

/** Payload of {@code LabSessionUpdated} v1 (runner to learning); the event id travels in the {@code eventId} header. */
public record LabSessionUpdatedEvent(
        String sessionId,
        String status,
        String stage,
        String endReason,
        String detail,
        Instant startedAt,
        Instant expiresAt,
        Instant occurredAt) {
}
