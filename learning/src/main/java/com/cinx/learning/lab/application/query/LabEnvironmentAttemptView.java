package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** One ENVIRONMENT submission as its learner reads it: every task of the release, passed or not, with the check's message. */
public record LabEnvironmentAttemptView(
        String id,
        String lessonId,
        String sessionId,
        LabAttemptPurpose purpose,
        LabAttemptStatus status,
        LabRunOutcome outcome,
        List<StepResult> steps,
        BigDecimal score,
        Boolean passed,
        Long durationMs,
        LocalDateTime createdAt,
        LocalDateTime finishedAt) {

    public record StepResult(String stepId, boolean passed, String message, long timeMs) {
    }
}
