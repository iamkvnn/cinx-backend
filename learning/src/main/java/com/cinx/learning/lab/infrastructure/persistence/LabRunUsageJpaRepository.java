package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface LabRunUsageJpaRepository extends JpaRepository<LabRunUsageJpaEntity, LabRunUsageJpaEntity.Key> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from LabRunUsageJpaEntity u where u.userId = :userId and u.periodKey = :periodKey")
    Optional<LabRunUsageJpaEntity> lock(String userId, String periodKey);
}
