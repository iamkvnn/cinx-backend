package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A line of the learner's ENVIRONMENT history; {@code totalSteps} is the release's, {@code passedSteps} is 0 until the submission is graded. */
public record LabEnvironmentAttemptSummaryView(
        String id,
        LabAttemptStatus status,
        BigDecimal score,
        Boolean passed,
        int passedSteps,
        int totalSteps,
        LocalDateTime createdAt) {
}
