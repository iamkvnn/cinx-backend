package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * AI video minutes come from the course owner's plan, whoever on the team pressed export: a build holds the minutes its
 * estimated length needs, is charged what the render measured (never more than it held), gets everything back when the
 * system failed it, and is charged only the rendered part when the author cancelled it.
 */
@Service
@RequiredArgsConstructor
public class AiVideoMinuteService {
    static final String MINUTES = "learning.instructor.ai-video.minutes";
    static final String MAX_MINUTES = "learning.instructor.ai-video.max-minutes";
    static final String SLIDES = "learning.instructor.ai-slides";

    private final AiVideoMinuteLedger ledger;
    private final SubscriptionFeatureAccess features;
    private final CatalogLookup catalogLookup;
    private final Clock clock;

    /** Why a build was not given minutes. */
    public enum Refusal {
        NOT_IN_PLAN, OVER_CAP, NO_MINUTES
    }

    /**
     * What the owner's plan allows now. The minute figures are null when the plan's quota is unlimited, and {@code
     * maxVideoMinutes} is null when a video has no length cap.
     */
    public record Allowance(boolean slidesAllowed, boolean videoAllowed, Long videoMinutesLeft, Long videoMinutesTotal,
                            Long maxVideoMinutes, Instant resetsAt) {
    }

    public Allowance allowance(String courseId) {
        String owner = owner(courseId);
        LocalDateTime now = LocalDateTime.now(clock);
        Instant resetsAt = YearMonth.now(clock).plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        if (owner == null) {
            return new Allowance(false, false, 0L, 0L, 0L, resetsAt);
        }
        Optional<Long> total = features.allowance(owner, MINUTES, now);
        boolean video = total.isPresent() && total.get() > 0;
        long cap = features.allowance(owner, MAX_MINUTES, now).orElse(0L);
        Long left = 0L;
        if (video) {
            left = total.get() == Long.MAX_VALUE ? null
                    : Math.max(0, total.get() - ledger.committed(owner, period()));
        }
        return new Allowance(features.hasFeature(owner, SLIDES, now), video,
                left, total.map(t -> t == Long.MAX_VALUE ? null : t).orElse(0L), cap == Long.MAX_VALUE ? null : cap, resetsAt);
    }

    /** Whether this course owner's plan grants AI video minutes at all (BR-AIC-03, 25). */
    public boolean videoAllowedFor(String ownerId) {
        return ownerId != null && features.allowance(ownerId, MINUTES, LocalDateTime.now(clock)).filter(total -> total > 0).isPresent();
    }

    /** Whether the owner's plan has slides (BR-AIC-03). */
    public boolean slidesAllowed(String courseId) {
        String owner = owner(courseId);
        return owner != null && features.hasFeature(owner, SLIDES, LocalDateTime.now(clock));
    }

    /** Holds the build's minutes in the caller's transaction; null when held. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Refusal hold(String courseId, String buildId, long minutes) {
        String owner = owner(courseId);
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<Long> limit = owner == null ? Optional.empty() : features.allowance(owner, MINUTES, now);
        if (limit.isEmpty() || limit.get() <= 0) {
            return Refusal.NOT_IN_PLAN;
        }
        long cap = features.allowance(owner, MAX_MINUTES, now).orElse(0L);
        if (cap != Long.MAX_VALUE && minutes > cap) {
            return Refusal.OVER_CAP;
        }
        return ledger.reserve(owner, period(), buildId, minutes, limit.get(), now) ? null : Refusal.NO_MINUTES;
    }

    /** The render finished: charge its measured length, at most what was held; no length means what was held. */
    public void settle(String buildId, long heldMinutes, Integer measuredSeconds) {
        Long charged = measuredSeconds == null || measuredSeconds <= 0 ? null : Math.min(minutes(measuredSeconds), heldMinutes);
        ledger.settle(buildId, charged, LocalDateTime.now(clock));
    }

    /** The system failed the build: nothing is charged. */
    public void release(String buildId) {
        ledger.release(buildId, LocalDateTime.now(clock));
    }

    /** The author cancelled: charge the rendered part, at most what was held, and free the rest. */
    public void chargeRendered(String buildId, long heldMinutes, Integer renderedSeconds) {
        long charged = renderedSeconds == null || renderedSeconds <= 0 ? 0 : Math.min(minutes(renderedSeconds), heldMinutes);
        ledger.settle(buildId, charged, LocalDateTime.now(clock));
    }

    /** Whole minutes, rounded up, at least one. */
    public static long minutes(double seconds) {
        return Math.max(1, (long) Math.ceil(seconds / 60.0));
    }

    private String owner(String courseId) {
        return catalogLookup.course(courseId).map(CourseInfo::getInstructorId).orElse(null);
    }

    private String period() {
        return "CM:" + YearMonth.now(clock);
    }
}
