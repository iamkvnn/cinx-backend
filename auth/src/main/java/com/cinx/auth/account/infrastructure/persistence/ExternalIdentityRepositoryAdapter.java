package com.cinx.auth.account.infrastructure.persistence;

import com.cinx.auth.account.domain.ExternalIdentityRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class ExternalIdentityRepositoryAdapter implements ExternalIdentityRepository {
    private final ExternalIdentityJpaRepository identities;

    @Override
    @Transactional(readOnly = true)
    public Optional<String> findAccountId(String provider, String subject) {
        return identities.findByProviderAndSubject(provider, subject).map(ExternalIdentityJpaEntity::getAccountId);
    }

    @Override
    @Transactional
    public void link(String accountId, String provider, String subject, String email, Instant now) {
        ExternalIdentityJpaEntity entity = new ExternalIdentityJpaEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setProvider(provider);
        entity.setSubject(subject);
        entity.setAccountId(accountId);
        entity.setEmail(email);
        entity.setCreatedAt(Times.local(now));
        identities.save(entity);
    }
}
