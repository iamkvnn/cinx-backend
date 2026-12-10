package com.cinx.learning.catalog.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface SubtitleMinuteHoldJpaRepository extends JpaRepository<SubtitleMinuteHoldJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from SubtitleMinuteHoldJpaEntity h where h.jobId = :jobId")
    Optional<SubtitleMinuteHoldJpaEntity> lock(String jobId);
}
