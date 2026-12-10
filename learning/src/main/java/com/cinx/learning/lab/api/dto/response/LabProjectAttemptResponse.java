package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabTestStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * One PROJECT attempt (the web's {@code LabProjectAttempt}). RUN: the visible tests with messages and the build log.
 * SUBMIT: the visible tests' status only ({@code message} and {@code buildLog} null), counts over every test. Hidden tests are never listed.
 */
public record LabProjectAttemptResponse(
        String id,
        String lessonId,
        LabAttemptPurpose purpose,
        LabAttemptStatus status,
        LabRunOutcome outcome,
        String buildLog,
        List<Test> tests,
        Integer passedTests,
        Integer totalTests,
        BigDecimal score,
        Boolean passed,
        Long durationMs,
        LocalDateTime createdAt,
        LocalDateTime finishedAt) implements LabAttemptPayload {

    @Schema(name = "LabProjectTestResult")
    public record Test(String testId, String file, String name, LabTestStatus status, long timeMs, String message) {
    }
}
