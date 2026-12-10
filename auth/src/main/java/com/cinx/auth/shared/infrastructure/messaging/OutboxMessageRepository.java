package com.cinx.auth.shared.infrastructure.messaging;
import com.cinx.common.messaging.OutboxRepository;
import com.cinx.common.messaging.OutboxStatus;

import java.util.List;

public interface OutboxMessageRepository extends OutboxRepository<OutboxMessage> {
    List<OutboxMessage> findTop100ByEventTypeAndStatusAndPayloadJsonContaining(String eventType, OutboxStatus status, String needle);
}
