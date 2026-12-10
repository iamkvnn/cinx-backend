package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A line of the learner's history; the counts cover every test that ran, as numbers only. */
public record LabAttemptSummaryView(
        String id,
        LabAttemptPurpose purpose,
        String runtimeId,
        LabAttemptStatus status,
        BigDecimal score,
        Boolean passed,
        int passedCases,
        int totalCases,
        LocalDateTime createdAt) {
}
