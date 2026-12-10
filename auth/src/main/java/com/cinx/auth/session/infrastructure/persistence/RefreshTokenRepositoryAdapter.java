package com.cinx.auth.session.infrastructure.persistence;

import com.cinx.auth.session.domain.RefreshToken;
import com.cinx.auth.session.domain.RefreshTokenRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Component
@RequiredArgsConstructor
class RefreshTokenRepositoryAdapter implements RefreshTokenRepository {
    private final RefreshTokenJpaRepository tokens;

    @Override
    @Transactional
    public RefreshToken save(RefreshToken token) {
        RefreshTokenJpaEntity entity = tokens.findById(token.getHash()).orElseGet(RefreshTokenJpaEntity::new);
        entity.setHash(token.getHash());
        entity.setSessionId(token.getSessionId());
        entity.setIssuedAt(Times.local(token.getIssuedAt()));
        entity.setUsedAt(Times.local(token.getUsedAt()));
        entity.setReplacedBy(token.getReplacedBy());
        tokens.save(entity);
        return token;
    }

    @Override
    @Transactional
    public Optional<RefreshToken> lockByHash(String hash) {
        return tokens.lockByHash(hash).map(entity -> new RefreshToken(entity.getHash(), entity.getSessionId(),
                Times.instant(entity.getIssuedAt()), Times.instant(entity.getUsedAt()), entity.getReplacedBy()));
    }
}
