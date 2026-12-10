package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A line of the learner's PROJECT history; the counts are over every test of a submission and null for a run. */
public record LabProjectAttemptSummaryView(
        String id,
        LabAttemptPurpose purpose,
        LabAttemptStatus status,
        BigDecimal score,
        Boolean passed,
        Integer passedTests,
        Integer totalTests,
        LocalDateTime createdAt) {
}
