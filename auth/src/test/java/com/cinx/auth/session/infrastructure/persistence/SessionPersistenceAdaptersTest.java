package com.cinx.auth.session.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.session.domain.AuthSession;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.session.domain.RefreshToken;
import com.cinx.auth.shared.domain.Client;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SessionPersistenceAdaptersTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    @Test
    void aSessionSurvivesTheRoundTripThroughEveryFinder() {
        AuthSessionJpaRepository repository = mock(AuthSessionJpaRepository.class);
        SessionRepositoryAdapter adapter = new SessionRepositoryAdapter(repository);
        AuthSession session = AuthSession.start("a1", Client.WEB, "Chrome", "urn:cinx:loa:1", List.of("pwd", "otp"), NOW);
        session.revoke(NOW.plusSeconds(30));
        when(repository.findById(session.getId())).thenReturn(Optional.empty());

        assertThat(adapter.save(session)).isSameAs(session);

        ArgumentCaptor<AuthSessionJpaEntity> saved = ArgumentCaptor.forClass(AuthSessionJpaEntity.class);
        verify(repository).save(saved.capture());
        AuthSessionJpaEntity row = saved.getValue();
        assertThat(row.getAmr()).isEqualTo("pwd,otp");
        assertThat(row.getRevokedAt()).isEqualTo(NOW_UTC.plusSeconds(30));
        when(repository.findById(session.getId())).thenReturn(Optional.of(row));
        when(repository.lockById(session.getId())).thenReturn(Optional.of(row));
        when(repository.findActive("a1", NOW_UTC)).thenReturn(List.of(row));
        assertThat(adapter.findById(session.getId())).get().usingRecursiveComparison().isEqualTo(session);
        assertThat(adapter.lockById(session.getId())).get().usingRecursiveComparison().isEqualTo(session);
        assertThat(adapter.findActiveByAccount("a1", NOW)).hasSize(1).first().usingRecursiveComparison().isEqualTo(session);
    }

    @Test
    void aChallengeSurvivesTheRoundTrip() {
        MfaChallengeJpaRepository repository = mock(MfaChallengeJpaRepository.class);
        MfaChallengeRepositoryAdapter adapter = new MfaChallengeRepositoryAdapter(repository);
        MfaChallenge challenge = MfaChallenge.issue("h1", "a1", MfaChallenge.Kind.MFA_REQUIRED, Client.ADMIN, "Mac",
                "google", NOW);
        challenge.setAttempts(2);
        challenge.setConsumedAt(NOW.plusSeconds(10));
        when(repository.findById("h1")).thenReturn(Optional.empty());

        adapter.save(challenge);

        ArgumentCaptor<MfaChallengeJpaEntity> saved = ArgumentCaptor.forClass(MfaChallengeJpaEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getAttempts()).isEqualTo(2);
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW_UTC.plus(MfaChallenge.LIFETIME));
        when(repository.lockByHash("h1")).thenReturn(Optional.of(saved.getValue()));
        assertThat(adapter.lockByHash("h1")).get().usingRecursiveComparison().isEqualTo(challenge);
    }

    @Test
    void aUsedRefreshTokenKeepsWhatReplacedIt() {
        RefreshTokenJpaRepository repository = mock(RefreshTokenJpaRepository.class);
        RefreshTokenRepositoryAdapter adapter = new RefreshTokenRepositoryAdapter(repository);
        RefreshToken token = RefreshToken.issue("h1", "s1", NOW);
        token.markUsed(NOW.plusSeconds(5), "h2");
        when(repository.findById("h1")).thenReturn(Optional.empty());

        adapter.save(token);

        ArgumentCaptor<RefreshTokenJpaEntity> saved = ArgumentCaptor.forClass(RefreshTokenJpaEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getUsedAt()).isEqualTo(NOW_UTC.plusSeconds(5));
        assertThat(saved.getValue().getReplacedBy()).isEqualTo("h2");
        when(repository.lockByHash("h1")).thenReturn(Optional.of(saved.getValue()));
        assertThat(adapter.lockByHash("h1")).get().usingRecursiveComparison().isEqualTo(token);
    }
}
