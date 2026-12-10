package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.domain.EmailCodePurpose;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

interface EmailCodeJpaRepository extends JpaRepository<EmailCodeJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EmailCodeJpaEntity c where c.accountId = :accountId and c.purpose = :purpose")
    Optional<EmailCodeJpaEntity> lock(String accountId, EmailCodePurpose purpose);
}
