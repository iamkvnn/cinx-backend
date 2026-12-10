package com.cinx.commerce.subscription.infrastructure.persistence;

import com.cinx.commerce.subscription.application.EntitlementFingerprints;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class EntitlementFingerprintsAdapter implements EntitlementFingerprints {
    private final PlanEntitlementFingerprintJpaRepository jpa;

    @Override
    @Transactional(readOnly = true)
    public Optional<String> find(String planVersionId) {
        return jpa.findById(planVersionId).map(PlanEntitlementFingerprintJpaEntity::getFingerprint);
    }

    @Override
    @Transactional
    public void save(String planVersionId, String fingerprint, LocalDateTime republishedAt) {
        PlanEntitlementFingerprintJpaEntity row = jpa.findById(planVersionId)
                .orElseGet(() -> PlanEntitlementFingerprintJpaEntity.builder().planVersionId(planVersionId).build());
        row.setFingerprint(fingerprint);
        row.setRepublishedAt(republishedAt);
        jpa.save(row);
    }
}
