package com.cinx.commerce.subscription.infrastructure.messaging;

import com.cinx.commerce.subscription.application.SubscriptionProvisioningService;
import com.cinx.commerce.subscription.infrastructure.persistence.AuthEligibilityProjection;
import com.cinx.commerce.subscription.infrastructure.persistence.AuthEligibilityProjectionRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The creator slot is new: an instructor who was already an instructor before it existed gets no authorization event
 * for it. On start, every account the stored roles name as an instructor goes through the same step an event would
 * run, which gives it a creator subscription (and a learner one when the move left it without). Idempotent.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "cinx.subscription.creator-catch-up", havingValue = "true", matchIfMissing = true)
public class CreatorSubscriptionCatchUp {
    private final AuthEligibilityProjectionRepository projections;
    private final SubscriptionProvisioningService provisioning;
    private final ObjectMapper objectMapper;

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        run();
    }

    /** Returns how many instructor accounts were brought up to date. */
    int run() {
        int done = 0;
        for (AuthEligibilityProjection projection : projections.findByRolesJsonContaining("INSTRUCTOR")) {
            try {
                provisioning.applyAuthorization(projection.getUserId(), projection.getAccountStatus(), roles(projection));
                done++;
            } catch (RuntimeException failure) {
                log.warn("Creator subscription catch-up failed for user {}", projection.getUserId(), failure);
            }
        }
        return done;
    }

    private List<String> roles(AuthEligibilityProjection projection) {
        try {
            return objectMapper.readValue(projection.getRolesJson(), new TypeReference<List<String>>() { });
        } catch (Exception unreadable) {
            return List.of();
        }
    }
}
