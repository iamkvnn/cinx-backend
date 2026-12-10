package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.query.CourseInfo;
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
 * Subtitle minutes come from the course owner's plan, one pool for automatic, manual and translation jobs: a job holds
 * the length the video declares, and is charged the length subtitle-ai measured (a translation, which measures none,
 * the length it held).
 */
@Service
@RequiredArgsConstructor
public class SubtitleMinuteService {
    static final String MINUTES = "learning.instructor.subtitle.minutes";
    static final String MAX_VIDEO_MINUTES = "learning.instructor.subtitle.max-video-minutes";

    private final SubtitleMinuteLedger ledger;
    private final SubscriptionFeatureAccess features;
    private final CatalogLookup catalogLookup;
    private final Clock clock;

    /** Why a job was not given minutes; the job records it so the Studio can say so. */
    public enum Refusal {
        NOT_IN_PLAN, VIDEO_TOO_LONG, NO_MINUTES, UNKNOWN_LENGTH
    }

    /**
     * Holds the job's minutes in the caller's transaction; null when held. An automatic job also needs a known
     * length within the plan's longest video; a manual one with no known length holds that longest video.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Refusal hold(String courseId, String jobId, Integer durationSeconds, boolean automatic) {
        String owner = catalogLookup.course(courseId).map(CourseInfo::getInstructorId).orElse(null);
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<Long> limit = owner == null ? Optional.empty() : features.allowance(owner, MINUTES, now);
        if (limit.isEmpty() || limit.get() <= 0) {
            return Refusal.NOT_IN_PLAN;
        }
        long longest = features.allowance(owner, MAX_VIDEO_MINUTES, now).orElse(0L);
        if (durationSeconds == null || durationSeconds <= 0) {
            if (automatic) {
                return Refusal.UNKNOWN_LENGTH;
            }
            long hold = Math.min(longest, limit.get());
            return reserve(owner, jobId, hold < 1 ? 1 : hold, limit.get(), now);
        }
        long minutes = minutes(durationSeconds);
        if (automatic && longest != Long.MAX_VALUE && minutes > longest) {
            return Refusal.VIDEO_TOO_LONG;
        }
        return reserve(owner, jobId, minutes, limit.get(), now);
    }

    /** The job finished: charge what subtitle-ai measured, or what was held when it did not say. */
    public void settle(String jobId, Double measuredSeconds) {
        ledger.settle(jobId, measuredSeconds == null || measuredSeconds <= 0 ? null : minutes(measuredSeconds), LocalDateTime.now(clock));
    }

    /** The job failed: nothing is charged. */
    public void release(String jobId) {
        ledger.release(jobId, LocalDateTime.now(clock));
    }

    private Refusal reserve(String owner, String jobId, long minutes, long limit, LocalDateTime now) {
        String period = "CM:" + YearMonth.now(clock);
        return ledger.reserve(owner, period, jobId, minutes, limit, now) ? null : Refusal.NO_MINUTES;
    }

    static long minutes(double seconds) {
        return Math.max(1, (long) Math.ceil(seconds / 60.0));
    }
}
