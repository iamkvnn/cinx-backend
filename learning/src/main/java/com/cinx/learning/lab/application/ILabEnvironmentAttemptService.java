package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabEnvironmentAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;

import java.util.List;

/** A learner's work on a released ENVIRONMENT lab. Every method checks the learner may study the lesson. */
public interface ILabEnvironmentAttemptService {
    LabEnvironmentLearnerView view(String userId, String lessonId);

    /** Grades the learner's READY machine by running every task's check in it; the same idempotency key returns the same submission. It costs no lab run. */
    LabEnvironmentAttemptView submit(String userId, String lessonId, String sessionId, String idempotencyKey);

    LabEnvironmentAttemptView attempt(String userId, String attemptId);

    /** Submissions, newest first */
    List<LabEnvironmentAttemptSummaryView> attempts(String userId, String lessonId);

}
