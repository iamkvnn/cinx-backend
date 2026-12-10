package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A line of the learner's PROJECT history (the web's {@code LabProjectAttemptSummary}). */
public record LabProjectAttemptSummaryResponse(
        String id,
        LabAttemptPurpose purpose,
        LabAttemptStatus status,
        BigDecimal score,
        Boolean passed,
        Integer passedTests,
        Integer totalTests,
        LocalDateTime createdAt) implements LabAttemptSummaryPayload {
}
