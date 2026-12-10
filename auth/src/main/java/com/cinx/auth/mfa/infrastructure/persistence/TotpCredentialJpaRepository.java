package com.cinx.auth.mfa.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface TotpCredentialJpaRepository extends JpaRepository<TotpCredentialJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from TotpCredentialJpaEntity c where c.accountId = :accountId")
    Optional<TotpCredentialJpaEntity> lock(String accountId);
}
