package com.cinx.learning.assessment.application;

import com.cinx.learning.assessment.application.command.GradeSubmissionCommand;
import com.cinx.learning.assessment.application.command.SaveCriteriaCommand;
import com.cinx.learning.assessment.application.query.AssignmentGradingView;
import com.cinx.learning.assessment.application.query.GradingSnapshot;

import java.util.List;

/** Grading from the instructor inbox: criteria, per-criterion scores, adjustments and feedback. */
public interface IAssignmentGradingService {
    AssignmentGradingView getGrading(String currentUserId, String lessonId);

    /** For the assistant's service identity only: no caller, so no ownership check here. */
    GradingSnapshot gradingSnapshot(String submissionId);

    /** A submitted PDF's bytes, for the assistant to read its text; same caller as the snapshot, no ownership check. */
    byte[] submissionPdf(String submissionId, String attachmentId);

    List<AssignmentGradingView.Criterion> saveCriteria(String currentUserId, String lessonId, SaveCriteriaCommand request);

    AssignmentGradingView.Submission grade(String currentUserId, String submissionId, GradeSubmissionCommand request);
}
