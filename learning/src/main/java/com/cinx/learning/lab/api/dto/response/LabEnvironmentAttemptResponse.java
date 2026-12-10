package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** One ENVIRONMENT submission (the web's {@code LabEnvironmentAttempt}): every task once graded, with the check's message. */
public record LabEnvironmentAttemptResponse(
        String id,
        String lessonId,
        String sessionId,
        LabAttemptPurpose purpose,
        LabAttemptStatus status,
        LabRunOutcome outcome,
        List<Step> steps,
        BigDecimal score,
        Boolean passed,
        Long durationMs,
        LocalDateTime createdAt,
        LocalDateTime finishedAt) implements LabAttemptPayload {

    @Schema(name = "LabEnvironmentStepResult")
    public record Step(String stepId, boolean passed, String message, long timeMs) {
    }
}
