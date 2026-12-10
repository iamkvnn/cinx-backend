package com.cinx.auth.mfa.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.mfa.domain.TotpCredential;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class MfaRepositoryAdaptersTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private final TotpCredentialJpaRepository credentials = mock(TotpCredentialJpaRepository.class);
    private final RecoveryCodeJpaRepository codes = mock(RecoveryCodeJpaRepository.class);

    @Test
    void aTotpCredentialSurvivesTheRoundTripAndCanBeDeleted() {
        TotpCredentialRepositoryAdapter adapter = new TotpCredentialRepositoryAdapter(credentials);
        TotpCredential credential = new TotpCredential("a1", "cipher", NOW.plusSeconds(60), 42L, NOW);
        when(credentials.findById("a1")).thenReturn(Optional.empty());

        assertThat(adapter.save(credential)).isSameAs(credential);

        ArgumentCaptor<TotpCredentialJpaEntity> saved = ArgumentCaptor.forClass(TotpCredentialJpaEntity.class);
        verify(credentials).save(saved.capture());
        assertThat(saved.getValue().getSecret()).isEqualTo("cipher");
        assertThat(saved.getValue().getConfirmedAt()).isEqualTo(NOW_UTC.plusSeconds(60));
        when(credentials.lock("a1")).thenReturn(Optional.of(saved.getValue()));
        assertThat(adapter.lock("a1")).get().usingRecursiveComparison().isEqualTo(credential);

        adapter.delete("a1");
        verify(credentials).deleteById("a1");
    }

    @Test
    void replacingRecoveryCodesDeletesTheOldOnesBeforeSavingEachNewHash() {
        new RecoveryCodeRepositoryAdapter(codes).replaceAll("a1", List.of("h1", "h2"), NOW);

        ArgumentCaptor<RecoveryCodeJpaEntity> saved = ArgumentCaptor.forClass(RecoveryCodeJpaEntity.class);
        InOrder order = inOrder(codes);
        order.verify(codes).deleteByAccountId("a1");
        order.verify(codes).flush();
        order.verify(codes, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(RecoveryCodeJpaEntity::getCodeHash).containsExactly("h1", "h2");
        assertThat(saved.getAllValues()).allSatisfy(row -> {
            assertThat(row.getAccountId()).isEqualTo("a1");
            assertThat(row.getCreatedAt()).isEqualTo(NOW_UTC);
        });
    }

    @Test
    void consumingAnUnusedCodeStampsIt() {
        RecoveryCodeJpaEntity row = new RecoveryCodeJpaEntity();
        when(codes.lockUnused("a1", "h1")).thenReturn(Optional.of(row));

        assertThat(new RecoveryCodeRepositoryAdapter(codes).consume("a1", "h1", NOW)).isTrue();

        assertThat(row.getUsedAt()).isEqualTo(NOW_UTC);
        verify(codes).save(row);
    }

    @Test
    void anUnknownCodeIsNotConsumedAndDeleteAllRemovesTheAccountsCodes() {
        when(codes.lockUnused("a1", "nope")).thenReturn(Optional.empty());
        RecoveryCodeRepositoryAdapter adapter = new RecoveryCodeRepositoryAdapter(codes);

        assertThat(adapter.consume("a1", "nope", NOW)).isFalse();
        verify(codes, never()).save(any());

        adapter.deleteAll("a1");
        verify(codes).deleteByAccountId("a1");
    }
}
