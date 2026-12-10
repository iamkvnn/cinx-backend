package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class AccountRepositoryAdapter implements AccountRepository {
    private final AccountJpaRepository accounts;

    @Override
    @Transactional(readOnly = true)
    public Optional<Account> findById(String id) {
        return accounts.findById(id).map(AccountRepositoryAdapter::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Account> findByEmailNormalized(String emailNormalized) {
        return accounts.findByEmailNormalized(emailNormalized).map(AccountRepositoryAdapter::toDomain);
    }

    @Override
    @Transactional
    public Optional<Account> lockByEmailNormalized(String emailNormalized) {
        return accounts.lockByEmailNormalized(emailNormalized).map(AccountRepositoryAdapter::toDomain);
    }

    @Override
    @Transactional
    public Optional<Account> lockById(String id) {
        return accounts.lockById(id).map(AccountRepositoryAdapter::toDomain);
    }

    @Override
    @Transactional
    public Account save(Account account) {
        AccountJpaEntity entity = accounts.findById(account.getId()).orElseGet(AccountJpaEntity::new);
        entity.setId(account.getId());
        entity.setEmail(account.getEmail());
        entity.setEmailNormalized(account.getEmailNormalized());
        entity.setDisplayName(account.getDisplayName());
        entity.setPasswordHash(account.getPasswordHash());
        entity.setStatus(account.getStatus());
        entity.setFailedLoginCount(account.getFailedLoginCount());
        entity.setLockedUntil(Times.local(account.getLockedUntil()));
        entity.setCreatedAt(Times.local(account.getCreatedAt()));
        entity.setVerifiedAt(Times.local(account.getVerifiedAt()));
        entity.setUpdatedAt(Times.local(account.getUpdatedAt()));
        entity.getRoles().retainAll(account.getRoles());
        entity.getRoles().addAll(account.getRoles());
        return toDomain(accounts.save(entity));
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<String> findIdsByRoleAndStatus(String role, com.cinx.auth.account.domain.AccountStatus status) {
        return accounts.findIdsByRoleAndStatus(role, status);
    }

    @Override
    @Transactional
    public int deleteUnverifiedCreatedBefore(Instant cutoff) {
        return accounts.deleteUnverifiedCreatedBefore(Times.local(cutoff));
    }

    private static Account toDomain(AccountJpaEntity entity) {
        return Account.builder().id(entity.getId()).email(entity.getEmail()).emailNormalized(entity.getEmailNormalized())
                .displayName(entity.getDisplayName()).passwordHash(entity.getPasswordHash()).status(entity.getStatus())
                .failedLoginCount(entity.getFailedLoginCount()).lockedUntil(Times.instant(entity.getLockedUntil()))
                .createdAt(Times.instant(entity.getCreatedAt())).verifiedAt(Times.instant(entity.getVerifiedAt()))
                .updatedAt(Times.instant(entity.getUpdatedAt())).roles(new LinkedHashSet<>(entity.getRoles()))
                .version(entity.getVersion()).build();
    }
}
