package com.cinx.auth.mfa.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface RecoveryCodeJpaRepository extends JpaRepository<RecoveryCodeJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from RecoveryCodeJpaEntity c where c.accountId = :accountId and c.codeHash = :hash and c.usedAt is null")
    Optional<RecoveryCodeJpaEntity> lockUnused(String accountId, String hash);

    @Modifying
    @Query("delete from RecoveryCodeJpaEntity c where c.accountId = :accountId")
    void deleteByAccountId(String accountId);
}
