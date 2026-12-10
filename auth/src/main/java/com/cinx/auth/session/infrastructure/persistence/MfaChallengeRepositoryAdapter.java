package com.cinx.auth.session.infrastructure.persistence;

import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.session.domain.MfaChallengeRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Component
@RequiredArgsConstructor
class MfaChallengeRepositoryAdapter implements MfaChallengeRepository {
    private final MfaChallengeJpaRepository challenges;

    @Override
    @Transactional
    public MfaChallenge save(MfaChallenge challenge) {
        MfaChallengeJpaEntity entity = challenges.findById(challenge.getHash()).orElseGet(MfaChallengeJpaEntity::new);
        entity.setHash(challenge.getHash());
        entity.setAccountId(challenge.getAccountId());
        entity.setKind(challenge.getKind());
        entity.setClient(challenge.getClient());
        entity.setDeviceName(challenge.getDeviceName());
        entity.setFirstFactor(challenge.getFirstFactor());
        entity.setAttempts(challenge.getAttempts());
        entity.setExpiresAt(Times.local(challenge.getExpiresAt()));
        entity.setConsumedAt(Times.local(challenge.getConsumedAt()));
        entity.setCreatedAt(Times.local(challenge.getCreatedAt()));
        challenges.save(entity);
        return challenge;
    }

    @Override
    @Transactional
    public Optional<MfaChallenge> lockByHash(String hash) {
        return challenges.lockByHash(hash).map(entity -> new MfaChallenge(entity.getHash(), entity.getAccountId(),
                entity.getKind(), entity.getClient(), entity.getDeviceName(), entity.getFirstFactor(), entity.getAttempts(),
                Times.instant(entity.getExpiresAt()), Times.instant(entity.getConsumedAt()),
                Times.instant(entity.getCreatedAt())));
    }
}
