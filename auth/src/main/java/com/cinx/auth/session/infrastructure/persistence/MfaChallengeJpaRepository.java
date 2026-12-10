package com.cinx.auth.session.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface MfaChallengeJpaRepository extends JpaRepository<MfaChallengeJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from MfaChallengeJpaEntity c where c.hash = :hash")
    Optional<MfaChallengeJpaEntity> lockByHash(String hash);
}
