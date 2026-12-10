package com.cinx.auth.session.infrastructure.persistence;

import com.cinx.auth.session.domain.AuthSession;
import com.cinx.auth.session.domain.SessionRepository;
import com.cinx.auth.shared.infrastructure.persistence.Times;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class SessionRepositoryAdapter implements SessionRepository {
    private final AuthSessionJpaRepository sessions;

    @Override
    @Transactional
    public AuthSession save(AuthSession session) {
        AuthSessionJpaEntity entity = sessions.findById(session.getId()).orElseGet(AuthSessionJpaEntity::new);
        entity.setId(session.getId());
        entity.setAccountId(session.getAccountId());
        entity.setClient(session.getClient());
        entity.setDeviceName(session.getDeviceName());
        entity.setAcr(session.getAcr());
        entity.setAmr(String.join(",", session.getAmr()));
        entity.setAuthTime(Times.local(session.getAuthTime()));
        entity.setCreatedAt(Times.local(session.getCreatedAt()));
        entity.setLastUsedAt(Times.local(session.getLastUsedAt()));
        entity.setIdleExpiresAt(Times.local(session.getIdleExpiresAt()));
        entity.setRevokedAt(Times.local(session.getRevokedAt()));
        sessions.save(entity);
        return session;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AuthSession> findById(String id) {
        return sessions.findById(id).map(SessionRepositoryAdapter::toDomain);
    }

    @Override
    @Transactional
    public Optional<AuthSession> lockById(String id) {
        return sessions.lockById(id).map(SessionRepositoryAdapter::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuthSession> findActiveByAccount(String accountId, Instant now) {
        return sessions.findActive(accountId, Times.local(now)).stream().map(SessionRepositoryAdapter::toDomain).toList();
    }

    private static AuthSession toDomain(AuthSessionJpaEntity entity) {
        return AuthSession.builder().id(entity.getId()).accountId(entity.getAccountId()).client(entity.getClient())
                .deviceName(entity.getDeviceName()).acr(entity.getAcr()).amr(Arrays.asList(entity.getAmr().split(",")))
                .authTime(Times.instant(entity.getAuthTime())).createdAt(Times.instant(entity.getCreatedAt()))
                .lastUsedAt(Times.instant(entity.getLastUsedAt())).idleExpiresAt(Times.instant(entity.getIdleExpiresAt()))
                .revokedAt(Times.instant(entity.getRevokedAt())).build();
    }
}
