package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabTestStatus;

import java.time.LocalDateTime;
import java.util.List;

/** A PROJECT's check of one draft content; {@code contentHash} tells whether it is the current draft's. */
public record LabProjectValidationView(
        String id,
        String contentHash,
        LabCheckStatus status,
        List<Test> tests,
        LabRunOutcome solutionOutcome,
        LabRunOutcome starterOutcome,
        String buildLog,
        List<Issue> issues,
        Long durationMs,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {

    public record Test(String id, String file, String name, boolean hidden, LabTestStatus solution, LabTestStatus starter, String message) {
    }

    public record Issue(LabCheck.IssueCode code, String file, String testId, String detail) {
    }
}
