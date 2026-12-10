package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface SubtitleMinuteUsageJpaRepository extends JpaRepository<SubtitleMinuteUsageJpaEntity, SubtitleMinuteUsageJpaEntity.Key> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from SubtitleMinuteUsageJpaEntity u where u.userId = :userId and u.periodKey = :periodKey")
    Optional<SubtitleMinuteUsageJpaEntity> lock(String userId, String periodKey);
}
