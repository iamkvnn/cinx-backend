package com.cinx.commerce.subscription.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "commerce_plan_entitlement_fingerprint")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
class PlanEntitlementFingerprintJpaEntity {
    @Id @Column(nullable = false, length = 36) private String planVersionId;
    @Column(nullable = false, length = 64) private String fingerprint;
    @Column(nullable = false) private LocalDateTime republishedAt;
}
