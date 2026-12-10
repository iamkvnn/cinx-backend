package com.cinx.user.friend.infrastructure.messaging;

import com.cinx.user.friend.domain.FriendRequest;
import com.cinx.user.friend.domain.FriendRequestStatus;
import com.cinx.user.shared.infrastructure.messaging.OutboxEventPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** The two payloads of contracts/asyncapi (user.friend.requested and user.friend.accepted v1) and their routing. */
class FriendEventProducerTest {
    private final OutboxEventPublisher outbox = mock(OutboxEventPublisher.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-10T08:00:00Z"), ZoneOffset.UTC);
    private final FriendEventProducer producer = new FriendEventProducer(outbox, clock);
    private final FriendRequest request = new FriendRequest("r1", "an", "binh", FriendRequestStatus.PENDING,
            LocalDateTime.parse("2026-11-10T08:00:00"), null);

    @Test
    void aRequestTellsTheRecipientWhoAsked() {
        producer.requested(request, "An Nguyễn");

        assertThat(payload("user.friend.requested")).containsExactly(
                Map.entry("requestId", "r1"), Map.entry("fromUserId", "an"), Map.entry("fromName", "An Nguyễn"),
                Map.entry("toUserId", "binh"), Map.entry("occurredAt", "2026-11-10T08:00:00Z"));
    }

    @Test
    void anAcceptTellsTheRequesterWhoAccepted() {
        producer.accepted(request, null);

        assertThat(payload("user.friend.accepted")).containsExactly(
                Map.entry("requestId", "r1"), Map.entry("accepterId", "binh"), Map.entry("accepterName", ""),
                Map.entry("requesterId", "an"), Map.entry("occurredAt", "2026-11-10T08:00:00Z"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> payload(String routingKey) {
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).enqueue(any(), eq("FriendRequest"), eq("r1"), eq(routingKey), eq("user.events.exchange"),
                eq(routingKey), payload.capture());
        return (Map<String, Object>) payload.getValue();
    }
}
