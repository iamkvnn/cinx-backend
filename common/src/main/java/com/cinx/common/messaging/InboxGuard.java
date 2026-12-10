package com.cinx.common.messaging;

import org.springframework.dao.DataIntegrityViolationException;

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Idempotency around a consumer's handler. Each service keeps its own inbox table because the row must commit with
 * the local mutation; this class holds only the control flow the services repeated.
 */
public final class InboxGuard {

    /** Does the work for one message; returns true when it should be recorded as processed. */
    @FunctionalInterface
    public interface Handler {
        boolean handle() throws Exception;
    }

    private InboxGuard() {
    }

    /**
     * Claims a message by inserting its inbox row in the caller's transaction (the key is unique).
     * Returns false on a duplicate, so the delivery is a successful no-op.
     */
    public static boolean claim(Runnable insert) {
        try {
            insert.run();
            return true;
        } catch (DataIntegrityViolationException duplicate) {
            return false;
        }
    }

    /**
     * Skips an already processed message, otherwise runs the handler and marks the message processed when the
     * handler says so. Returns true when the handler ran; a handler failure propagates and nothing is marked.
     */
    public static boolean runOnce(String messageId, Predicate<String> processed, Consumer<String> markProcessed,
                                  Handler handler) throws Exception {
        if (processed.test(messageId)) {
            return false;
        }
        if (handler.handle()) {
            markProcessed.accept(messageId);
        }
        return true;
    }
}
