package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.command.StartLabAttemptCommand;
import com.cinx.learning.lab.application.query.LabAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabAttemptView;
import com.cinx.learning.lab.application.query.LabLearnerView;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabRunResult;

import java.util.List;

/** A learner's work on a released lab. Every method but `kindOfLesson` checks the learner may study the lesson. */
public interface ILabAttemptService {
    LabLearnerView view(String userId, String lessonId);

    void saveWorkspace(String userId, String lessonId, String runtimeId, String source);

    /** Runs the visible tests, or once on custom input; nothing is graded */
    LabAttemptView run(String userId, String lessonId, StartLabAttemptCommand command);

    /** Grades every test; the same idempotency key returns the same submission */
    LabAttemptView submit(String userId, String lessonId, StartLabAttemptCommand command, String idempotencyKey);

    LabAttemptView attempt(String userId, String attemptId);

    /** Runs and submissions, newest first */
    List<LabAttemptSummaryView> attempts(String userId, String lessonId);

    /** The kind of the lesson's lab, which tells the controller which service answers; it checks no access, the service that answers does */
    LabKind kindOfLesson(String userId, String lessonId);

    /** The kind of the lab an attempt of this learner ran on */
    LabKind kindOfAttempt(String userId, String attemptId);

    /**
     * Stores the runner's result once (a second result for a finished attempt is ignored): scores a submission, charges
     * the held run (or gives it back when the runner failed), records the lesson's progress, and advances an instructor's check.
     */
    void complete(String attemptId, LabRunResult result);

    /** Ends attempts the runner never answered, as runner failures; returns how many */
    int sweep();
}
