package com.cinx.auth.account.infrastructure.scheduling;

import com.cinx.auth.account.domain.AccountRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;

/** A PENDING_VERIFICATION account older than 7 days is deleted (spec: vòng đời tài khoản). */
@Component
@RequiredArgsConstructor
class UnverifiedAccountCleanupJob {
    private static final Logger LOG = LoggerFactory.getLogger(UnverifiedAccountCleanupJob.class);
    private final AccountRepository accounts;
    private final Clock clock;

    @Scheduled(cron = "0 17 3 * * *")
    @Transactional
    void purge() {
        int removed = accounts.deleteUnverifiedCreatedBefore(clock.instant().minus(Duration.ofDays(7)));
        if (removed > 0) LOG.info("Deleted {} unverified accounts older than 7 days", removed);
    }
}
