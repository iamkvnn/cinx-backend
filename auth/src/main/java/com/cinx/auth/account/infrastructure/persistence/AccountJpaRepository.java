package com.cinx.auth.account.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.Optional;

interface AccountJpaRepository extends JpaRepository<AccountJpaEntity, String> {
    Optional<AccountJpaEntity> findByEmailNormalized(String emailNormalized);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccountJpaEntity a where a.emailNormalized = :emailNormalized")
    Optional<AccountJpaEntity> lockByEmailNormalized(String emailNormalized);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccountJpaEntity a where a.id = :id")
    Optional<AccountJpaEntity> lockById(String id);

    @Query("select a.id from AccountJpaEntity a join a.roles r where r = :role and a.status = :status")
    java.util.List<String> findIdsByRoleAndStatus(String role, com.cinx.auth.account.domain.AccountStatus status);

    @Modifying
    @Query("delete from AccountJpaEntity a where a.status = com.cinx.auth.account.domain.AccountStatus.PENDING_VERIFICATION"
            + " and a.createdAt < :cutoff")
    int deleteUnverifiedCreatedBefore(LocalDateTime cutoff);
}
