package com.cinx.auth.mfa.infrastructure.persistence;

import com.cinx.auth.mfa.domain.RecoveryCodeRepository;
import com.cinx.auth.mfa.domain.TotpCredential;
import com.cinx.auth.mfa.domain.TotpCredentialRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class TotpCredentialRepositoryAdapter implements TotpCredentialRepository {
    private final TotpCredentialJpaRepository credentials;

    @Override
    @Transactional
    public Optional<TotpCredential> lock(String accountId) {
        return credentials.lock(accountId).map(entity -> new TotpCredential(entity.getAccountId(), entity.getSecret(),
                Times.instant(entity.getConfirmedAt()), entity.getLastUsedStep(), Times.instant(entity.getCreatedAt())));
    }

    @Override
    @Transactional
    public TotpCredential save(TotpCredential credential) {
        TotpCredentialJpaEntity entity = credentials.findById(credential.getAccountId()).orElseGet(TotpCredentialJpaEntity::new);
        entity.setAccountId(credential.getAccountId());
        entity.setSecret(credential.getSecretCiphertext());
        entity.setConfirmedAt(Times.local(credential.getConfirmedAt()));
        entity.setLastUsedStep(credential.getLastUsedStep());
        entity.setCreatedAt(Times.local(credential.getCreatedAt()));
        credentials.save(entity);
        return credential;
    }

    @Override
    @Transactional
    public void delete(String accountId) {
        credentials.deleteById(accountId);
    }
}

@Component
@RequiredArgsConstructor
class RecoveryCodeRepositoryAdapter implements RecoveryCodeRepository {
    private final RecoveryCodeJpaRepository codes;

    @Override
    @Transactional
    public void replaceAll(String accountId, List<String> hashes, Instant now) {
        codes.deleteByAccountId(accountId);
        codes.flush();
        for (String hash : hashes) {
            RecoveryCodeJpaEntity entity = new RecoveryCodeJpaEntity();
            entity.setId(UUID.randomUUID().toString());
            entity.setAccountId(accountId);
            entity.setCodeHash(hash);
            entity.setCreatedAt(Times.local(now));
            codes.save(entity);
        }
    }

    @Override
    @Transactional
    public boolean consume(String accountId, String hash, Instant now) {
        return codes.lockUnused(accountId, hash).map(entity -> {
            entity.setUsedAt(Times.local(now));
            codes.save(entity);
            return true;
        }).orElse(false);
    }

    @Override
    @Transactional
    public void deleteAll(String accountId) {
        codes.deleteByAccountId(accountId);
    }
}
