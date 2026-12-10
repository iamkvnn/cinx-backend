package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabCheckView;
import com.cinx.learning.lab.application.query.LabReleaseView;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabRunResult;

import java.util.List;

/** Checks of a lab draft and its releases (BR-LAB-01, BR-LAB-02). The instructor methods check the caller edits the course. */
public interface ILabReleaseService {
    /** The latest check of the lesson's draft, or null before the first */
    LabCheckView validation(String userId, String courseId, String lessonId);

    /** Published and retired releases and the ROOT ones under or past an admin's review, newest first */
    List<LabReleaseView> releases(String userId, String courseId, String lessonId);

    /**
     * Publishes the release whose check passed on exactly this content, retiring the one learners had. A ROOT lab's release
     * (403 FEATURE_NOT_ENTITLED without the plan's feature) instead waits as PENDING_REVIEW and learners keep the published one.
     */
    LabReleaseView publish(String userId, String courseId, String lessonId, String contentHash);

    /** Advances a check when one of its runs ends; a run of a superseded or finished check is ignored */
    void onAttemptFinished(String attemptId, LabRunResult result);

    /** A release as the runner reads it, any status (a check runs on a candidate); for the runner's service identity only */
    LabRunnerBundle runnerBundle(String releaseId);
}
