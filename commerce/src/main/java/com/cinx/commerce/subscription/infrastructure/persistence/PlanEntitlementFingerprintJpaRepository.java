package com.cinx.commerce.subscription.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

interface PlanEntitlementFingerprintJpaRepository extends JpaRepository<PlanEntitlementFingerprintJpaEntity, String> {
}
