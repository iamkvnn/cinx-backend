package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabAttemptStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A line of the learner's ENVIRONMENT history (the web's {@code LabEnvironmentAttemptSummary}). */
public record LabEnvironmentAttemptSummaryResponse(
        String id,
        LabAttemptStatus status,
        BigDecimal score,
        Boolean passed,
        int passedSteps,
        int totalSteps,
        LocalDateTime createdAt) implements LabAttemptSummaryPayload {
}
