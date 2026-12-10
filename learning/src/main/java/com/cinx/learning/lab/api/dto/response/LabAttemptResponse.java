package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** One attempt (the web's {@code LabAttempt}); {@code cases} holds the visible tests only, {@code score} counts them all. */
public record LabAttemptResponse(
        String id,
        String lessonId,
        LabAttemptPurpose purpose,
        String runtimeId,
        LabAttemptStatus status,
        LabRunOutcome outcome,
        String compileOutput,
        String customInput,
        String customOutput,
        List<CaseResult> cases,
        BigDecimal score,
        Boolean passed,
        LocalDateTime createdAt,
        LocalDateTime finishedAt) implements LabAttemptPayload {

    @Schema(name = "LabAttemptCaseResult")
    public record CaseResult(String caseId, String name, boolean visible, LabCaseStatus status, long timeMs, long memoryKb, int weight,
                             String input, String expected, String stdout, String stderr) {
    }
}
