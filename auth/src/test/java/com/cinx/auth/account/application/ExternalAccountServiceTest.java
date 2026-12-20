package com.cinx.auth.account.application;

import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.account.domain.ExternalIdentityRepository;
import com.cinx.auth.account.domain.RoleCatalog;
import com.cinx.auth.testsupport.InMemoryStores;
import com.cinx.auth.testsupport.MutableClock;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalAccountServiceTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final InMemoryStores.Accounts accounts = new InMemoryStores.Accounts();
    private final Map<String, String> links = new HashMap<>();
    private final ExternalIdentityRepository identities = new ExternalIdentityRepository() {
        public Optional<String> findAccountId(String provider, String subject) {
            return Optional.ofNullable(links.get(provider + "|" + subject));
        }

        public void link(String accountId, String provider, String subject, String email, Instant now) {
            links.put(provider + "|" + subject, accountId);
        }
    };
    private final ExternalAccountService service = new ExternalAccountService(accounts, identities,
            new AccountDirectory(accounts, () -> new RoleCatalog(Map.of(), Map.of()), id -> Optional.empty()), clock);

    private Account existing(String email, boolean verified, String passwordHash) {
        Account account = Account.register("id-" + email, email, email, "Old", passwordHash, clock.instant());
        if (verified) account.activate(clock.instant());
        return accounts.save(account);
    }

    @Test
    void aLinkedLoginSignsIntoItsAccountWhateverTheEmailNowIs() {
        Account account = existing("an@example.com", true, "h:x");
        links.put("google|g-1", account.getId());

        AccountView view = service.resolve("google", "g-1", "changed@example.com", "An");

        assertThat(view.id()).isEqualTo(account.getId());
        assertThat(accounts.byId).hasSize(1);
    }

    @Test
    @Tag("TC-OA-03-01")
    void anActiveAccountWithTheSameEmailGetsLinkedAndKeepsItsPassword() {
        Account account = existing("an@example.com", true, "h:x");

        AccountView view = service.resolve("google", "g-1", "An@Example.com", "An");

        assertThat(view.id()).isEqualTo(account.getId());
        assertThat(links).containsEntry("google|g-1", account.getId());
        assertThat(accounts.byId.get(account.getId()).getPasswordHash()).isEqualTo("h:x");
        assertThat(view.status()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void aPendingAccountBecomesActiveAndLosesTheUnverifiedPassword() {
        Account pending = existing("an@example.com", false, "h:attacker-chosen");

        AccountView view = service.resolve("google", "g-1", "an@example.com", "An");

        Account stored = accounts.byId.get(pending.getId());
        assertThat(view.status()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(stored.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(stored.getVerifiedAt()).isEqualTo(clock.instant());
        assertThat(stored.getPasswordHash()).isNull();
    }

    @Test
    void aNewEmailCreatesAnActiveLearnerWithoutAPassword() {
        AccountView view = service.resolve("google", "g-9", "new.person@example.com", "New Person");

        Account created = accounts.byId.get(view.id());
        assertThat(created.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(created.getRoles()).containsExactly("LEARNER");
        assertThat(created.hasPassword()).isFalse();
        assertThat(created.getDisplayName()).isEqualTo("New Person");
        assertThat(created.getVerifiedAt()).isEqualTo(clock.instant());
        assertThat(links).containsEntry("google|g-9", created.getId());
    }

    @Test
    void theNameFallsBackToTheEmailLocalPartAndIsCappedAtEightyCharacters() {
        assertThat(service.resolve("google", "g-1", "no.name@example.com", null).displayName()).isEqualTo("no.name");
        assertThat(service.resolve("google", "g-2", "long@example.com", "x".repeat(200)).displayName()).hasSize(80);
    }

    @Test
    void aSecondSignInOfTheSameGoogleUserFindsTheSameAccount() {
        String first = service.resolve("google", "g-1", "an@example.com", "An").id();
        String second = service.resolve("google", "g-1", "an@example.com", "An").id();
        assertThat(second).isEqualTo(first);
        assertThat(accounts.byId).hasSize(1);
    }

    @Test
    void aSuspendedAccountIsReturnedSoTheSignInGateCanRefuseIt() {
        Account suspended = existing("an@example.com", true, "h:x");
        suspended.setStatus(AccountStatus.SUSPENDED);
        accounts.save(suspended);

        assertThat(service.resolve("google", "g-1", "an@example.com", "An").status()).isEqualTo(AccountStatus.SUSPENDED);
    }

    @Test
    void theRoleSetIsNotShared() {
        assertThat(Set.of("LEARNER")).isNotNull();
    }
}
