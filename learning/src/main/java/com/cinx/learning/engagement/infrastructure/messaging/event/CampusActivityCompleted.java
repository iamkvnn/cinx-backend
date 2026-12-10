package com.cinx.learning.engagement.infrastructure.messaging.event;

/** `campus.activity.completed` v1 from the campus service (contracts/asyncapi/cinx-events.yaml). */
public record CampusActivityCompleted(String eventId, String userId, String zoneId, String activity,
                                      Integer correct, Integer total, Integer minutes, String occurredAt) {
}
