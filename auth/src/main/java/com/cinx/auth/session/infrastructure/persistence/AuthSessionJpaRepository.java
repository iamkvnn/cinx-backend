package com.cinx.auth.session.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface AuthSessionJpaRepository extends JpaRepository<AuthSessionJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AuthSessionJpaEntity s where s.id = :id")
    Optional<AuthSessionJpaEntity> lockById(String id);

    @Query("select s from AuthSessionJpaEntity s where s.accountId = :accountId and s.revokedAt is null"
            + " and s.idleExpiresAt > :now order by s.lastUsedAt desc")
    List<AuthSessionJpaEntity> findActive(String accountId, LocalDateTime now);
}
