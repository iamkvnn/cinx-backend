package com.cinx.learning.catalog.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public record AiLessonBuildsResponse(Allowance allowance, List<AiLessonBuildResponse> builds) {
    @Schema(description = "What the course owner's plan allows. The minute figures are null when the quota is unlimited, "
            + "maxVideoMinutes null when a video has no cap.")
    public record Allowance(
            boolean slidesAllowed,
            boolean videoAllowed,
            Long videoMinutesLeft,
            Long videoMinutesTotal,
            Long maxVideoMinutes,
            @Schema(description = "When the monthly minutes are given again (UTC)")
            Instant resetsAt
    ) {
    }
}
