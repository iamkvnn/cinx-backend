package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabKind;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * What CozX may read about a learner's lab (BR-LAB-32): only what the learner's own page already shows, cut to size. Never a
 * hidden test, a check or solve script, or a solution.
 *
 * @param items  the visible tests (CODE, PROJECT) or the tasks (ENVIRONMENT), by name, in order
 * @param latest the learner's newest graded run or submission; null before the first
 */
public record LabTutorContextView(
        String lessonId,
        String courseId,
        String lessonTitle,
        LabKind kind,
        String statement,
        List<String> items,
        Attempt latest) {

    /** {@code log} is the compile or build output when the learner's page shows it */
    public record Attempt(String id, LabAttemptPurpose purpose, BigDecimal score, Boolean passed, String log, List<Failure> failures,
                          LocalDateTime createdAt) {
    }

    /** A visible test or a task that did not pass: its name, the status, and the message the learner saw */
    public record Failure(String name, String status, String message) {
    }
}
