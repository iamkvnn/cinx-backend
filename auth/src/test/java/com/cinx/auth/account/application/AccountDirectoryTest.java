package com.cinx.auth.account.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.account.application.port.RoleCatalogLoader;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.account.domain.RoleCatalog;
import com.cinx.auth.identity.application.IdentityRestrictions;
import com.cinx.auth.testsupport.InMemoryStores;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AccountDirectoryTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final InMemoryStores.Accounts accounts = new InMemoryStores.Accounts();
    private final RoleCatalogLoader loader = mock(RoleCatalogLoader.class);
    private final IdentityRestrictions restrictions = mock(IdentityRestrictions.class);
    private final AccountDirectory directory = new AccountDirectory(accounts, loader, restrictions);

    @BeforeEach
    void setUp() {
        when(loader.load()).thenReturn(new RoleCatalog(Map.of("ADMIN", Set.of("OPERATOR")),
                Map.of("OPERATOR", Set.of("course:write"))));
        Account account = Account.register("a1", "an@example.com", "an@example.com", "An", "hash", NOW);
        account.activate(NOW);
        accounts.save(account);
    }

    @Test
    void theViewCarriesEffectiveRolesAndEntitlementsAndLoadsTheCatalogOnce() {
        directory.addRoles("a1", Set.of("ADMIN"));

        AccountView view = directory.find("a1").orElseThrow();

        assertThat(view.status()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(view.staff()).isTrue();
        assertThat(view.hasPassword()).isTrue();
        assertThat(view.roles()).containsExactly("ADMIN", "LEARNER", "OPERATOR");
        assertThat(view.entitlements()).containsExactly("course:write");
        assertThat(directory.effectiveRoles("a1")).containsExactly("ADMIN", "LEARNER", "OPERATOR");
        verify(loader, times(1)).load();
    }

    @Test
    void aLiveBanShowsAsBannedUntilItsExpiry() {
        Instant until = NOW.plusSeconds(3600);
        when(restrictions.activeBan("a1")).thenReturn(Optional.of(new IdentityRestrictions.ActiveBan(until)));

        AccountView view = directory.find("a1").orElseThrow();

        assertThat(view.status()).isEqualTo(AccountStatus.BANNED);
        assertThat(view.banExpiresAt()).isEqualTo(until);
    }

    @Test
    void rolesAreAddedAndRemovedOnTheStoredAccount() {
        directory.addRoles("a1", Set.of("INSTRUCTOR"));
        assertThat(directory.directRoles("a1")).containsExactlyInAnyOrder("LEARNER", "INSTRUCTOR");
        assertThat(directory.findActiveAccountIdsWithRole("INSTRUCTOR")).containsExactly("a1");

        directory.removeRoles("a1", Set.of("INSTRUCTOR"));
        assertThat(directory.directRoles("a1")).containsExactly("LEARNER");
        assertThat(directory.emailOf("a1")).contains("an@example.com");
    }

    @Test
    void anUnknownAccountHasNothingAndRoleChangesCreateNothing() {
        directory.addRoles("ghost", Set.of("ADMIN"));
        directory.removeRoles("ghost", Set.of("ADMIN"));

        assertThat(accounts.byId).doesNotContainKey("ghost");
        assertThat(directory.find("ghost")).isEmpty();
        assertThat(directory.emailOf("ghost")).isEmpty();
        assertThat(directory.directRoles("ghost")).isEmpty();
        assertThat(directory.effectiveRoles("ghost")).isEmpty();
    }
}
