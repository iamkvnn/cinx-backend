package com.cinx.auth.shared.infrastructure.messaging;

import com.cinx.common.messaging.OutboxStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Once an AuthMailCodeRequested row is published, the plain code has done its job: it is removed from payload_json so
 * the outbox table never holds a usable code. Runs in the relay's transaction.
 */
@Component
public class MailCodeOutboxRedactor {
    private static final Logger LOG = LoggerFactory.getLogger(MailCodeOutboxRedactor.class);
    static final String EVENT_TYPE = "AuthMailCodeRequested";

    private final OutboxMessageRepository outbox;
    private final ObjectMapper objectMapper;

    public MailCodeOutboxRedactor(OutboxMessageRepository outbox, ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    /** Removes {@code code} from every published row that still has it; returns how many rows changed. */
    public int redactPublished() {
        List<OutboxMessage> rows = outbox.findTop100ByEventTypeAndStatusAndPayloadJsonContaining(EVENT_TYPE,
                OutboxStatus.PUBLISHED, "\"code\"");
        int changed = 0;
        for (OutboxMessage row : rows) {
            try {
                if (objectMapper.readTree(row.getPayloadJson()) instanceof ObjectNode payload && payload.has("code")) {
                    payload.remove("code");
                    row.setPayloadJson(objectMapper.writeValueAsString(payload));
                    outbox.save(row);
                    changed++;
                }
            } catch (Exception unreadable) {
                LOG.warn("Cannot redact outbox row {}: {}", row.getEventId(), unreadable.toString());
            }
        }
        return changed;
    }
}
