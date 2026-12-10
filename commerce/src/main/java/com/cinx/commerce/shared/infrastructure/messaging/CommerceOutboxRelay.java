package com.cinx.commerce.shared.infrastructure.messaging;

import com.cinx.common.messaging.AbstractOutboxRelay;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Publishes commerce's committed outbox rows through the shared relay. */
@Component
public class CommerceOutboxRelay extends AbstractOutboxRelay<CommerceOutbox> {
    static final String ENTITLEMENTS_CHANGED = "commerce.subscription.entitlements.changed";

    private final boolean entitlementPublicationEnabled;

    public CommerceOutboxRelay(CommerceOutboxRepository repository, RabbitTemplate rabbitTemplate, ObjectMapper objectMapper,
                               @Value("${cinx.entitlement.publication-enabled:false}") boolean entitlementPublicationEnabled) {
        super(repository, rabbitTemplate, objectMapper);
        this.entitlementPublicationEnabled = entitlementPublicationEnabled;
    }

    @Scheduled(fixedDelayString = "${commerce.outbox.fixed-delay-ms:1000}")
    @Transactional
    public void relay() {
        publishPending();
    }

    /** Entitlement rows stay pending while the consumer-first rollout switch is off; switching it on publishes them. */
    @Override
    protected boolean shouldPublish(CommerceOutbox message) {
        return entitlementPublicationEnabled || !ENTITLEMENTS_CHANGED.equals(message.getEventType());
    }
}
