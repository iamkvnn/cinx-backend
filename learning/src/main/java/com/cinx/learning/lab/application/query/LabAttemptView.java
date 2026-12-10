package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** One attempt as its learner reads it: visible tests only; hidden ones count toward the score and are never named. */
public record LabAttemptView(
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
        LocalDateTime finishedAt) {

    public record CaseResult(String caseId, String name, boolean visible, LabCaseStatus status, long timeMs, long memoryKb, int weight,
                             String input, String expected, String stdout, String stderr) {
    }
}
