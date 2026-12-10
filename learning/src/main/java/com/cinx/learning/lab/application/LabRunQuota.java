package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Optional;

/**
 * Lab runs per calendar month from the learner's plan ({@code learning.lab.runs}, BR-LAB-10): a RUN or SUBMIT holds one
 * run when it is queued, is charged when it is graded, and is given back when the runner fails it.
 */
@Service
@RequiredArgsConstructor
public class LabRunQuota {
    static final String RUNS = "learning.lab.runs";

    private final LabRunLedger ledger;
    private final SubscriptionFeatureAccess features;
    private final Clock clock;

    /** Holds one run in the caller's transaction, or refuses: not in the plan, or none left this month. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void hold(String userId, String attemptId) {
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<Long> limit = features.allowance(userId, RUNS, now);
        if (limit.isEmpty() || limit.get() <= 0) {
            throw new BadRequestException(ErrorCode.FEATURE_NOT_ENTITLED, "Lab runs are not part of this plan");
        }
        if (!ledger.reserve(userId, period(), attemptId, limit.get(), now)) {
            throw new BadRequestException(ErrorCode.QUOTA_EXCEEDED, "No lab runs left in this month's plan");
        }
    }

    public void settle(String attemptId) {
        ledger.settle(attemptId, LocalDateTime.now(clock));
    }

    public void release(String attemptId) {
        ledger.release(attemptId, LocalDateTime.now(clock));
    }

    /** Runs left this month; null when unlimited, 0 when the plan has none */
    public Long left(String userId) {
        Optional<Long> limit = features.allowance(userId, RUNS, LocalDateTime.now(clock));
        if (limit.isEmpty()) {
            return 0L;
        }
        if (limit.get() == Long.MAX_VALUE) {
            return null;
        }
        return Math.max(0, limit.get() - ledger.spent(userId, period()));
    }

    private String period() {
        return "CM:" + YearMonth.now(clock);
    }
}
