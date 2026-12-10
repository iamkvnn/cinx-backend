package com.cinx.learning.assessment.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.assessment.application.command.LineCommentCommand;
import com.cinx.learning.assessment.application.query.AssignmentGradingView;
import com.cinx.learning.assessment.domain.AssignmentSubmission;
import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachment;
import com.cinx.learning.assessment.domain.SubmissionLineComment;
import com.cinx.learning.assessment.domain.SubmissionLineCommentRepository;
import com.cinx.learning.catalog.application.ObjectStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class SubmissionReviewService implements ISubmissionReviewService {
    private final SubmissionLineCommentRepository commentRepository;
    private final AssessmentAuthorization assessmentAuthorization;
    private final ObjectStorage s3Service;

    @Override
    @Transactional
    public AssignmentGradingView.LineComment addComment(String currentUserId, String submissionId, LineCommentCommand request) {
        AssignmentSubmission submission = assessmentAuthorization.requireAssignmentSubmissionInstructor(currentUserId, submissionId);
        requireAttachment(submission, request.attachmentId());
        SubmissionLineComment comment = commentRepository.save(SubmissionLineComment.builder()
                .submissionId(submission.getId())
                .attachmentId(request.attachmentId())
                .line(request.line())
                .content(request.content().trim())
                .authorId(currentUserId)
                .build());
        return AssignmentGradingService.toComment(comment);
    }

    @Override
    @Transactional
    public void deleteComment(String currentUserId, String submissionId, String commentId) {
        AssignmentSubmission submission = assessmentAuthorization.requireAssignmentSubmissionInstructor(currentUserId, submissionId);
        SubmissionLineComment comment = commentRepository.findById(commentId)
                .filter(c -> c.getSubmissionId().equals(submission.getId()))
                .orElseThrow(() -> new NotFoundException("Comment not found"));
        if (!comment.getAuthorId().equals(currentUserId)) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "Only the author can delete this comment");
        }
        commentRepository.delete(comment);
    }

    /** No transaction: the object store is read outside any. */
    @Override
    public AssignmentGradingView.AttachmentText readAttachmentText(String currentUserId, String submissionId, String attachmentId) {
        AssignmentSubmission submission = assessmentAuthorization.requireAssignmentSubmissionInstructor(currentUserId, submissionId);
        AssignmentSubmissionAttachment attachment = requireAttachment(submission, attachmentId);
        if (!SubmissionFiles.isTextType(attachment.getFileName(), attachment.getFileType())) {
            throw new BadRequestException(ErrorCode.ATTACHMENT_NOT_TEXT, "This attachment is not a text file");
        }
        if (attachment.getFileSize() == null || attachment.getFileSize() > SubmissionFiles.MAX_TEXT_BYTES) {
            throw new BadRequestException(ErrorCode.ATTACHMENT_TOO_LARGE, "Only files up to 512 KB are shown inline");
        }
        return new AssignmentGradingView.AttachmentText(s3Service.readTextObject(attachment.getFileKey()));
    }

    private static AssignmentSubmissionAttachment requireAttachment(AssignmentSubmission submission, String attachmentId) {
        List<AssignmentSubmissionAttachment> attachments = submission.getAttachments() == null ? List.of() : submission.getAttachments();
        return attachments.stream()
                .filter(a -> a.getId().equals(attachmentId))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Attachment not found"));
    }
}
