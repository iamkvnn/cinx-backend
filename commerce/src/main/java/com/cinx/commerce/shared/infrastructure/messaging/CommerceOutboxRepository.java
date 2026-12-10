package com.cinx.commerce.shared.infrastructure.messaging;

import com.cinx.common.messaging.OutboxRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface CommerceOutboxRepository extends OutboxRepository<CommerceOutbox> {
    /** Redeclared because commerce keeps its rows in commerce_outbox, not outbox_message. */
    @Override
    @Query(value = """
            SELECT * FROM commerce_outbox
            WHERE status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP(6)
            ORDER BY created_at LIMIT 50 FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<CommerceOutbox> lockPendingBatch();
}
