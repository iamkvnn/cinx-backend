package com.cinx.learning.catalog.application.query;

import java.time.Instant;
import java.util.List;

/** A lesson's builds, newest first, with what the course owner's plan allows. */
public record AiLessonBuildsView(Allowance allowance, List<AiLessonBuildView> builds) {
    /** The minute figures are null when the plan's quota is unlimited; {@code maxVideoMinutes} null when a video has no cap. */
    public record Allowance(boolean slidesAllowed, boolean videoAllowed, Long videoMinutesLeft, Long videoMinutesTotal,
                            Long maxVideoMinutes, Instant resetsAt) {
    }
}
