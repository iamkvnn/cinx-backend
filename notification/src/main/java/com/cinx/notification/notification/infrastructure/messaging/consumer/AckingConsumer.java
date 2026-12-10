package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.common.messaging.InboxGuard;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;

/**
 * The manual-ack skeleton every notification listener shares: a message already processed is acked and skipped, the
 * handler runs, a handled message is marked processed and acked, and a failure nacks without requeue.
 */
@Slf4j
final class AckingConsumer {

    /** What the handler did with the message: PROCESSED is marked in the inbox, IGNORED is only acked. */
    enum Outcome { PROCESSED, IGNORED }

    @FunctionalInterface
    interface Handler {
        Outcome handle() throws Exception;
    }

    private AckingConsumer() {
    }

    static void consume(IdempotencyService idempotencyService, Channel channel, long tag, String messageId,
                        String what, Handler handler) {
        try {
            InboxGuard.runOnce(messageId, idempotencyService::isProcessed, idempotencyService::markSuccess,
                    () -> handler.handle() == Outcome.PROCESSED);
            channel.basicAck(tag, false);
        } catch (Exception e) {
            log.error("Error processing {}", what, e);
            nack(channel, tag);
        }
    }

    static void ack(Channel channel, long tag) {
        try {
            channel.basicAck(tag, false);
        } catch (Exception ex) {
            log.error("Error acking message", ex);
        }
    }

    static void nack(Channel channel, long tag) {
        try {
            channel.basicNack(tag, false, false);
        } catch (Exception ex) {
            log.error("Error nacking message", ex);
        }
    }
}
