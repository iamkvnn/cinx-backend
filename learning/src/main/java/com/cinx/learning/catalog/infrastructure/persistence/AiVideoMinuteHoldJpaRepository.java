package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface AiVideoMinuteHoldJpaRepository extends JpaRepository<AiVideoMinuteHoldJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from AiVideoMinuteHoldJpaEntity h where h.buildId = :buildId")
    Optional<AiVideoMinuteHoldJpaEntity> lock(String buildId);
}
