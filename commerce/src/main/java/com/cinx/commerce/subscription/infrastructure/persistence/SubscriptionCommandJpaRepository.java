package com.cinx.commerce.subscription.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

interface SubscriptionCommandJpaRepository extends JpaRepository<SubscriptionCommandJpaEntity, String> {
    List<SubscriptionCommandJpaEntity> findBySubjectIdAndCommandTypeAndStatusOrderByCreatedAtDesc(String subjectId, String commandType, String status);

    Optional<SubscriptionCommandJpaEntity> findBySubjectIdAndIdempotencyKey(String subjectId, String idempotencyKey);
}
