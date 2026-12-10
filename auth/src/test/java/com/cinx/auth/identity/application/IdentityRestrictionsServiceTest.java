package com.cinx.auth.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cinx.auth.identity.domain.IdentityAccount;
import com.cinx.auth.identity.domain.IdentityAccountRepository;
import com.cinx.auth.identity.domain.IdentityStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IdentityRestrictionsServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private final IdentityAccountRepository accounts = mock(IdentityAccountRepository.class);
    private final IdentityRestrictionsService service =
            new IdentityRestrictionsService(accounts, Clock.fixed(NOW, ZoneOffset.UTC));

    private Optional<IdentityRestrictions.ActiveBan> banFor(IdentityStatus status, LocalDateTime expiresAt) {
        when(accounts.findById("u1")).thenReturn(Optional.of(IdentityAccount.builder().userId("u1").status(status)
                .banExpiresAt(expiresAt).build()));
        return service.activeBan("u1");
    }

    @Test
    void aTimedBanHoldsUntilItEnds() {
        assertThat(banFor(IdentityStatus.BANNED, NOW_UTC.plusHours(1)))
                .contains(new IdentityRestrictions.ActiveBan(NOW.plusSeconds(3600)));
        assertThat(banFor(IdentityStatus.BANNED, NOW_UTC)).isEmpty();
    }

    @Test
    void aBanWithoutExpiryIsIndefinite() {
        assertThat(banFor(IdentityStatus.BANNED, null)).contains(new IdentityRestrictions.ActiveBan(null));
    }

    @Test
    void anActiveOrUnknownUserIsNotBanned() {
        assertThat(banFor(IdentityStatus.ACTIVE, NOW_UTC.plusHours(1))).isEmpty();
        assertThat(service.activeBan("ghost")).isEmpty();
    }
}
