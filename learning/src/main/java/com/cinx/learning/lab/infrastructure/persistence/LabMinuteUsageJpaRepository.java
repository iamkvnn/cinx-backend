package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface LabMinuteUsageJpaRepository extends JpaRepository<LabMinuteUsageJpaEntity, LabMinuteUsageJpaEntity.Key> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from LabMinuteUsageJpaEntity u where u.userId = :userId and u.periodKey = :periodKey")
    Optional<LabMinuteUsageJpaEntity> lock(String userId, String periodKey);
}
