package com.cinx.auth.account.infrastructure.scheduling;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.account.domain.AccountRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class UnverifiedAccountCleanupJobTest {
    @Test
    void accountsUnverifiedForSevenDaysArePurged() {
        AccountRepository accounts = mock(AccountRepository.class);
        Instant now = Instant.parse("2026-12-10T03:17:00Z");
        Instant cutoff = Instant.parse("2026-12-03T03:17:00Z");
        when(accounts.deleteUnverifiedCreatedBefore(cutoff)).thenReturn(2);

        new UnverifiedAccountCleanupJob(accounts, Clock.fixed(now, ZoneOffset.UTC)).purge();

        verify(accounts).deleteUnverifiedCreatedBefore(cutoff);
    }
}
