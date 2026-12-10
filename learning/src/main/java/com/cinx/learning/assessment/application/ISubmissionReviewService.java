package com.cinx.learning.assessment.application;

import com.cinx.learning.assessment.application.command.LineCommentCommand;
import com.cinx.learning.assessment.application.query.AssignmentGradingView;

/** Reading a submission as an instructor: line comments and the text of an attached file. */
public interface ISubmissionReviewService {
    AssignmentGradingView.LineComment addComment(String currentUserId, String submissionId, LineCommentCommand request);

    void deleteComment(String currentUserId, String submissionId, String commentId);

    AssignmentGradingView.AttachmentText readAttachmentText(String currentUserId, String submissionId, String attachmentId);
}
