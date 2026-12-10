package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface LabRunHoldJpaRepository extends JpaRepository<LabRunHoldJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from LabRunHoldJpaEntity h where h.attemptId = :attemptId")
    Optional<LabRunHoldJpaEntity> lock(String attemptId);
}
