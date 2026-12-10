package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.domain.LabSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Machine minutes per calendar month from the user's plan: a session holds its length when it starts (shortened to what is
 * left), is charged the minutes it used when it ends, and gives the hold back when it fails. A learner's machine counts against
 * {@code learning.lab.environment-minutes}; an instructor's test machine against {@code studio.lab.test-machine-minutes}. Both
 * share the ledger tables, apart by the period key ({@code CM:} and {@code TM:}), so a user who is both has two separate counts.
 */
@Service
@RequiredArgsConstructor
public class LabMinuteQuota {
    static final String MINUTES = "learning.lab.environment-minutes";
    static final String TEST_MINUTES = "studio.lab.test-machine-minutes";

    private final LabMinuteLedger ledger;
    private final SubscriptionFeatureAccess features;
    private final LabEnvironmentCatalog catalog;
    private final Clock clock;

    /** Refuses a learner who could not start a session now: no allowance in the plan, or fewer minutes left than a start needs. */
    public void ensureCanStart(String userId) {
        ensureCanStart(userId, LabSession.Purpose.LEARN);
    }

    public void ensureCanStart(String userId, LabSession.Purpose purpose) {
        allowance(userId, purpose, LocalDateTime.now(clock));
        Long left = left(userId, purpose);
        if (left != null && left < catalog.session().minStartMinutes()) {
            throw new BadRequestException(ErrorCode.QUOTA_EXCEEDED, purpose == LabSession.Purpose.AUTHOR
                    ? "No test machine minutes left in this month's plan" : "No machine minutes left in this month's plan");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OptionalInt tryHold(String userId, String sessionId, int wantedMinutes) {
        return tryHold(userId, sessionId, LabSession.Purpose.LEARN, wantedMinutes);
    }

    /**
     * Holds min(wanted, left) in the caller's transaction and returns it; empty, with nothing held, when the plan has no
     * allowance or fewer minutes are left than a start needs. It never throws, so a refused hold cannot roll the caller back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OptionalInt tryHold(String userId, String sessionId, LabSession.Purpose purpose, int wantedMinutes) {
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<Long> allowed = features.allowance(userId, featureOf(purpose), now);
        if (allowed.isEmpty() || allowed.get() <= 0) {
            return OptionalInt.empty();
        }
        long limit = allowed.get();
        String period = period(purpose);
        long left = limit == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0, limit - ledger.spent(userId, period));
        if (left < catalog.session().minStartMinutes()) {
            return OptionalInt.empty();
        }
        int held = (int) Math.min(wantedMinutes, left);
        return ledger.reserve(userId, period, sessionId, held, limit, now) ? OptionalInt.of(held) : OptionalInt.empty();
    }

    /** Charges the minutes a session used: at least one, at most what it held; returns the charge. */
    public int settle(String sessionId, long usedSeconds, int heldMinutes) {
        int charged = (int) Math.min(heldMinutes, Math.max(1, (usedSeconds + 59) / 60));
        ledger.settle(sessionId, charged, LocalDateTime.now(clock));
        return charged;
    }

    public void release(String sessionId) {
        ledger.release(sessionId, LocalDateTime.now(clock));
    }

    /** Minutes left this month; null when unlimited, 0 when the plan has none */
    public Long left(String userId) {
        return left(userId, LabSession.Purpose.LEARN);
    }

    public Long left(String userId, LabSession.Purpose purpose) {
        Optional<Long> limit = features.allowance(userId, featureOf(purpose), LocalDateTime.now(clock));
        if (limit.isEmpty()) {
            return 0L;
        }
        if (limit.get() == Long.MAX_VALUE) {
            return null;
        }
        return Math.max(0, limit.get() - ledger.spent(userId, period(purpose)));
    }

    private long allowance(String userId, LabSession.Purpose purpose, LocalDateTime now) {
        Optional<Long> limit = features.allowance(userId, featureOf(purpose), now);
        if (limit.isEmpty() || limit.get() <= 0) {
            throw new BadRequestException(ErrorCode.FEATURE_NOT_ENTITLED, purpose == LabSession.Purpose.AUTHOR
                    ? "Test machines are not part of this plan" : "Lab machines are not part of this plan");
        }
        return limit.get();
    }

    private static String featureOf(LabSession.Purpose purpose) {
        return purpose == LabSession.Purpose.AUTHOR ? TEST_MINUTES : MINUTES;
    }

    private String period(LabSession.Purpose purpose) {
        return (purpose == LabSession.Purpose.AUTHOR ? "TM:" : "CM:") + YearMonth.now(clock);
    }
}
