package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabTestStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * One PROJECT attempt as its learner reads it. RUN: the visible tests with messages, and the build log. SUBMIT: the visible
 * tests' status only, no text, and the counts over every test. A hidden test is never named.
 */
public record LabProjectAttemptView(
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
        LocalDateTime finishedAt) {

    public record Test(String testId, String file, String name, LabTestStatus status, long timeMs, String message) {
    }
}
