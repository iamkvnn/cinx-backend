package com.cinx.auth.account.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AccountTest {
    private static final Instant T0 = Instant.parse("2026-11-24T10:00:00Z");

    private Account account() {
        return Account.register("id-1", "An@Example.com", "an@example.com", "An", "hash", T0);
    }

    private void miss(Account account, int times, Instant now) {
        for (int i = 0; i < times; i++) account.recordFailedLogin(now);
    }

    @Test
    void fourMissesDoNotLock() {
        Account account = account();
        miss(account, 4, T0);
        assertThat(account.isLocked(T0)).isFalse();
    }

    @Test
    void lockGrowsOneFiveThenFifteenMinutes() {
        Account account = account();
        miss(account, 5, T0);
        assertThat(account.getLockedUntil()).isEqualTo(T0.plus(Duration.ofMinutes(1)));

        Instant later = T0.plus(Duration.ofMinutes(2));
        assertThat(account.isLocked(later)).isFalse();
        miss(account, 5, later);
        assertThat(account.getLockedUntil()).isEqualTo(later.plus(Duration.ofMinutes(5)));

        Instant afterThat = later.plus(Duration.ofMinutes(6));
        miss(account, 5, afterThat);
        assertThat(account.getLockedUntil()).isEqualTo(afterThat.plus(Duration.ofMinutes(15)));

        Instant last = afterThat.plus(Duration.ofMinutes(16));
        miss(account, 5, last);
        assertThat(account.getLockedUntil()).isEqualTo(last.plus(Duration.ofMinutes(15)));
    }

    @Test
    void reportsTheSecondsLeftWhileLocked() {
        Account account = account();
        miss(account, 5, T0);
        assertThat(account.lockSecondsLeft(T0.plusSeconds(20))).isEqualTo(40);
        assertThat(account.lockSecondsLeft(T0.plusSeconds(61))).isZero();
    }

    @Test
    void aSuccessfulLoginStartsTheCountOver() {
        Account account = account();
        miss(account, 5, T0);
        account.recordSuccessfulLogin(T0.plusSeconds(70));
        assertThat(account.getFailedLoginCount()).isZero();
        assertThat(account.isLocked(T0.plusSeconds(70))).isFalse();
        miss(account, 5, T0.plusSeconds(80));
        assertThat(account.getLockedUntil()).isEqualTo(T0.plusSeconds(80).plus(Duration.ofMinutes(1)));
    }

    @Test
    void staffIsEveryRoleExceptLearnerAndInstructor() {
        Account account = account();
        assertThat(account.isStaff()).isFalse();
        account.setRoles(Set.of("LEARNER", "INSTRUCTOR"));
        assertThat(account.isStaff()).isFalse();
        account.setRoles(Set.of("LEARNER", "SUPPORT_AGENT"));
        assertThat(account.isStaff()).isTrue();
    }

    @Test
    void newAccountsAreUnverifiedLearners() {
        Account account = account();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        assertThat(account.getRoles()).containsExactly("LEARNER");
        account.activate(T0);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getVerifiedAt()).isEqualTo(T0);
    }
}
