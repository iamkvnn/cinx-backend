package com.cinx.learning.entitlement.infrastructure.persistence;

import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class SubscriptionFeatureAccessAdapter implements SubscriptionFeatureAccess {
    private final UserEntitlementProjectionRepository projectionRepository;
    private final UserFeatureEntitlementRepository featureRepository;

    @Override
    @Transactional(readOnly = true)
    public boolean hasFeature(String userId, String featureKey, LocalDateTime now) {
        return activeFeature(userId, featureKey, now).map(feature -> Boolean.TRUE.equals(feature.getEnabled())).orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Long> allowance(String userId, String featureKey, LocalDateTime now) {
        return activeFeature(userId, featureKey, now)
                .map(feature -> Boolean.TRUE.equals(feature.getQuotaUnlimited()) ? Long.MAX_VALUE
                        : feature.getQuotaLimit() == null ? 0L : feature.getQuotaLimit());
    }

    /** The feature row while the subscription is active (or in grace), fresh, and the feature not expired. */
    private Optional<UserFeatureEntitlement> activeFeature(String userId, String featureKey, LocalDateTime now) {
        if (featureKey == null || featureKey.isBlank()) {
            return Optional.empty();
        }
        UserEntitlementProjection projection = projectionRepository.findById(userId).orElse(null);
        if (projection == null || !("ACTIVE".equalsIgnoreCase(projection.getAccessStatus())
                || "GRACE".equalsIgnoreCase(projection.getAccessStatus()))) {
            return Optional.empty();
        }
        if (projection.getEffectiveUntil() != null && !projection.getEffectiveUntil().isAfter(now)) {
            return Optional.empty();
        }
        if (projection.getReconcileBy() != null && !projection.getReconcileBy().isAfter(now)) {
            return Optional.empty();
        }
        return featureRepository.findByUserIdAndFeatureKey(userId, featureKey)
                .filter(feature -> feature.getEffectiveUntil() == null || feature.getEffectiveUntil().isAfter(now));
    }
}
