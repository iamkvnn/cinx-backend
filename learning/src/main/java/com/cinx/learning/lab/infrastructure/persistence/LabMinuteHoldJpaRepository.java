package com.cinx.learning.lab.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface LabMinuteHoldJpaRepository extends JpaRepository<LabMinuteHoldJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from LabMinuteHoldJpaEntity h where h.sessionId = :sessionId")
    Optional<LabMinuteHoldJpaEntity> lock(String sessionId);
}
