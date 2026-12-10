package com.cinx.learning.entitlement.application;

import java.time.LocalDateTime;
import java.util.Optional;

/** What the other features ask of the subscription entitlement projection that commerce keeps current. */
public interface SubscriptionFeatureAccess {
    /** Whether the learner's subscription is active (or in grace) at {@code now} and grants the feature. */
    boolean hasFeature(String userId, String featureKey, LocalDateTime now);

    /**
     * The number a QUOTA or LIMIT feature grants at {@code now}: {@link Long#MAX_VALUE} when unlimited, empty when the
     * subscription is not active or the plan has no such feature.
     */
    Optional<Long> allowance(String userId, String featureKey, LocalDateTime now);
}
