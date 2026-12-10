package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabProjectAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabProjectAttemptView;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;

import java.util.List;
import java.util.Map;

/**
 * A learner's work on a released PROJECT lab. Every method checks the learner may study the lesson. {@code files} maps a
 * path to its content: an editable path of the lab, or a new file of the learner's own; a fixed path is refused.
 */
public interface ILabProjectAttemptService {
    LabProjectLearnerView view(String userId, String lessonId);

    void saveWorkspace(String userId, String lessonId, Map<String, String> files);

    /** Runs the visible tests; nothing is graded */
    LabProjectAttemptView run(String userId, String lessonId, Map<String, String> files);

    /** Grades every test of the release's list; the same idempotency key returns the same submission */
    LabProjectAttemptView submit(String userId, String lessonId, Map<String, String> files, String idempotencyKey);

    LabProjectAttemptView attempt(String userId, String attemptId);

    /** Runs and submissions, newest first */
    List<LabProjectAttemptSummaryView> attempts(String userId, String lessonId);

}
