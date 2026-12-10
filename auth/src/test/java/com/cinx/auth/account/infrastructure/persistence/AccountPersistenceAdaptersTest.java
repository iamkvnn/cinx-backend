package com.cinx.auth.account.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.account.domain.EmailCode;
import com.cinx.auth.account.domain.EmailCodePurpose;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AccountPersistenceAdaptersTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private final AccountJpaRepository accounts = mock(AccountJpaRepository.class);
    private final AccountRepositoryAdapter adapter = new AccountRepositoryAdapter(accounts);

    private static Account account() {
        return Account.builder().id("a1").email("An@Example.com").emailNormalized("an@example.com").displayName("An")
                .passwordHash("hash").status(AccountStatus.ACTIVE).failedLoginCount(3).lockedUntil(NOW.plusSeconds(60))
                .createdAt(NOW).verifiedAt(NOW).updatedAt(NOW).roles(new LinkedHashSet<>(Set.of("LEARNER"))).build();
    }

    private AccountJpaEntity saveAndCapture(Account account) {
        when(accounts.save(any())).thenAnswer(call -> call.getArgument(0));
        adapter.save(account);
        ArgumentCaptor<AccountJpaEntity> saved = ArgumentCaptor.forClass(AccountJpaEntity.class);
        verify(accounts).save(saved.capture());
        return saved.getValue();
    }

    @Test
    void savingANewAccountWritesEveryColumnInUtc() {
        when(accounts.findById("a1")).thenReturn(Optional.empty());

        AccountJpaEntity row = saveAndCapture(account());

        assertThat(row.getId()).isEqualTo("a1");
        assertThat(row.getEmail()).isEqualTo("An@Example.com");
        assertThat(row.getEmailNormalized()).isEqualTo("an@example.com");
        assertThat(row.getPasswordHash()).isEqualTo("hash");
        assertThat(row.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(row.getFailedLoginCount()).isEqualTo(3);
        assertThat(row.getLockedUntil()).isEqualTo(NOW_UTC.plusSeconds(60));
        assertThat(row.getCreatedAt()).isEqualTo(NOW_UTC);
        assertThat(row.getVerifiedAt()).isEqualTo(NOW_UTC);
        assertThat(row.getRoles()).containsExactly("LEARNER");
    }

    @Test
    void savingAnExistingAccountReplacesItsRolesOnTheSameRow() {
        AccountJpaEntity stored = new AccountJpaEntity();
        stored.getRoles().addAll(Set.of("LEARNER", "INSTRUCTOR"));
        when(accounts.findById("a1")).thenReturn(Optional.of(stored));

        AccountJpaEntity row = saveAndCapture(account());

        assertThat(row).isSameAs(stored);
        assertThat(row.getRoles()).containsExactly("LEARNER");
    }

    @Test
    void everyFinderMapsTheRowBackToTheAccount() {
        AccountJpaEntity row = saveAndCapture(account());
        when(accounts.findById("a1")).thenReturn(Optional.of(row));
        when(accounts.findByEmailNormalized("an@example.com")).thenReturn(Optional.of(row));
        when(accounts.lockByEmailNormalized("an@example.com")).thenReturn(Optional.of(row));
        when(accounts.lockById("a1")).thenReturn(Optional.of(row));

        for (Optional<Account> found : List.of(adapter.findById("a1"), adapter.findByEmailNormalized("an@example.com"),
                adapter.lockByEmailNormalized("an@example.com"), adapter.lockById("a1"))) {
            assertThat(found).get().usingRecursiveComparison().isEqualTo(account());
        }
    }

    @Test
    void roleLookupAndPurgeGoToTheRepository() {
        when(accounts.findIdsByRoleAndStatus("LEARNER", AccountStatus.ACTIVE)).thenReturn(List.of("a1"));
        when(accounts.deleteUnverifiedCreatedBefore(NOW_UTC)).thenReturn(2);

        assertThat(adapter.findIdsByRoleAndStatus("LEARNER", AccountStatus.ACTIVE)).containsExactly("a1");
        assertThat(adapter.deleteUnverifiedCreatedBefore(NOW)).isEqualTo(2);
    }

    @Test
    void anEmailCodeSurvivesTheRoundTrip() {
        EmailCodeJpaRepository codes = mock(EmailCodeJpaRepository.class);
        EmailCodeRepositoryAdapter codeAdapter = new EmailCodeRepositoryAdapter(codes);
        EmailCodePurpose purpose = EmailCodePurpose.values()[0];
        EmailCode code = new EmailCode("c1", "a1", purpose, "codehash", NOW.plusSeconds(600), 2, NOW.plusSeconds(5),
                NOW.plusSeconds(1), NOW);
        when(codes.findById("c1")).thenReturn(Optional.empty());

        assertThat(codeAdapter.save(code)).isSameAs(code);

        ArgumentCaptor<EmailCodeJpaEntity> saved = ArgumentCaptor.forClass(EmailCodeJpaEntity.class);
        verify(codes).save(saved.capture());
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW_UTC.plusSeconds(600));
        when(codes.lock("a1", purpose)).thenReturn(Optional.of(saved.getValue()));
        assertThat(codeAdapter.lock("a1", purpose)).get().usingRecursiveComparison().isEqualTo(code);
    }

    @Test
    void linkingAnExternalIdentityStoresItAndLookupReturnsTheAccount() {
        ExternalIdentityJpaRepository identities = mock(ExternalIdentityJpaRepository.class);
        ExternalIdentityRepositoryAdapter identityAdapter = new ExternalIdentityRepositoryAdapter(identities);

        identityAdapter.link("a1", "google", "sub-1", "an@example.com", NOW);

        ArgumentCaptor<ExternalIdentityJpaEntity> saved = ArgumentCaptor.forClass(ExternalIdentityJpaEntity.class);
        verify(identities).save(saved.capture());
        assertThat(saved.getValue().getId()).isNotBlank();
        assertThat(saved.getValue().getProvider()).isEqualTo("google");
        assertThat(saved.getValue().getSubject()).isEqualTo("sub-1");
        assertThat(saved.getValue().getCreatedAt()).isEqualTo(NOW_UTC);
        when(identities.findByProviderAndSubject("google", "sub-1")).thenReturn(Optional.of(saved.getValue()));
        assertThat(identityAdapter.findAccountId("google", "sub-1")).contains("a1");
    }
}
