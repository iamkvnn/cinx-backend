package com.cinx.user.friend.infrastructure.messaging;

import com.cinx.user.friend.application.FriendEvents;
import com.cinx.user.friend.domain.FriendRequest;
import com.cinx.user.shared.infrastructure.messaging.OutboxEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** user.friend.requested and user.friend.accepted v1 (contracts/asyncapi), written to the outbox in the caller's transaction. */
@Component
@RequiredArgsConstructor
public class FriendEventProducer implements FriendEvents {
    static final String EXCHANGE = "user.events.exchange";
    static final String REQUESTED = "user.friend.requested";
    static final String ACCEPTED = "user.friend.accepted";

    private final OutboxEventPublisher outbox;
    private final Clock clock;

    @Override
    public void requested(FriendRequest request, String fromName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", request.getId());
        payload.put("fromUserId", request.getFromUserId());
        payload.put("fromName", fromName == null ? "" : fromName);
        payload.put("toUserId", request.getToUserId());
        payload.put("occurredAt", Instant.now(clock).toString());
        publish(REQUESTED, request.getId(), payload);
    }

    @Override
    public void accepted(FriendRequest request, String accepterName) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", request.getId());
        payload.put("accepterId", request.getToUserId());
        payload.put("accepterName", accepterName == null ? "" : accepterName);
        payload.put("requesterId", request.getFromUserId());
        payload.put("occurredAt", Instant.now(clock).toString());
        publish(ACCEPTED, request.getId(), payload);
    }

    private void publish(String routingKey, String requestId, Map<String, Object> payload) {
        outbox.enqueue(UUID.randomUUID().toString(), "FriendRequest", requestId, routingKey, EXCHANGE, routingKey, payload);
    }
}
