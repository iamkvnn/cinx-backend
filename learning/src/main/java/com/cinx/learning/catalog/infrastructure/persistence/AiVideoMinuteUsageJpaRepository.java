package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface AiVideoMinuteUsageJpaRepository extends JpaRepository<AiVideoMinuteUsageJpaEntity, AiVideoMinuteUsageJpaEntity.Key> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AiVideoMinuteUsageJpaEntity u where u.userId = :userId and u.periodKey = :periodKey")
    Optional<AiVideoMinuteUsageJpaEntity> lock(String userId, String periodKey);
}
