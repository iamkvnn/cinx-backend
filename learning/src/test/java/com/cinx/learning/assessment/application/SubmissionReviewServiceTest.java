package com.cinx.learning.assessment.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.assessment.application.command.LineCommentCommand;
import com.cinx.learning.assessment.domain.AssignmentSubmission;
import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachment;
import com.cinx.learning.assessment.domain.SubmissionLineComment;
import com.cinx.learning.assessment.domain.SubmissionLineCommentRepository;
import com.cinx.learning.catalog.application.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SubmissionReviewServiceTest {
    @Mock
    private SubmissionLineCommentRepository comments;
    @Mock
    private AssessmentAuthorization authorization;
    @Mock
    private ObjectStorage storage;
    @InjectMocks
    private SubmissionReviewService service;

    private AssignmentSubmissionAttachment attachment;
    private AssignmentSubmission submission;

    @BeforeEach
    void setUp() {
        attachment = AssignmentSubmissionAttachment.builder().fileName("Main.java").fileKey("k").fileSize(10L).build();
        attachment.setId("f1");
        submission = new AssignmentSubmission();
        submission.setId("s1");
        submission.setAttachments(List.of(attachment));
        when(authorization.requireAssignmentSubmissionInstructor("teacher", "s1")).thenReturn(submission);
    }

    @Test
    void aCommentIsStoredTrimmedUnderTheAuthor() {
        when(comments.save(any())).thenAnswer(call -> call.getArgument(0));

        service.addComment("teacher", "s1", new LineCommentCommand("f1", 4, "  rename this  "));

        ArgumentCaptor<SubmissionLineComment> saved = ArgumentCaptor.forClass(SubmissionLineComment.class);
        verify(comments).save(saved.capture());
        assertThat(saved.getValue().getContent()).isEqualTo("rename this");
        assertThat(saved.getValue().getAuthorId()).isEqualTo("teacher");
        assertThat(saved.getValue().getLine()).isEqualTo(4);
    }

    @Test
    void aCommentNeedsAnAttachmentOfTheSubmission() {
        assertThatThrownBy(() -> service.addComment("teacher", "s1", new LineCommentCommand("other", 1, "x")))
                .isInstanceOf(NotFoundException.class);
        submission.setAttachments(null);
        assertThatThrownBy(() -> service.readAttachmentText("teacher", "s1", "f1")).isInstanceOf(NotFoundException.class);
        verify(comments, never()).save(any());
    }

    @Test
    void onlyTheAuthorDeletesACommentOfThisSubmission() {
        SubmissionLineComment mine = SubmissionLineComment.builder().submissionId("s1").authorId("teacher").build();
        SubmissionLineComment theirs = SubmissionLineComment.builder().submissionId("s1").authorId("other").build();
        SubmissionLineComment elsewhere = SubmissionLineComment.builder().submissionId("s2").authorId("teacher").build();
        when(comments.findById("mine")).thenReturn(Optional.of(mine));
        when(comments.findById("theirs")).thenReturn(Optional.of(theirs));
        when(comments.findById("elsewhere")).thenReturn(Optional.of(elsewhere));

        service.deleteComment("teacher", "s1", "mine");

        verify(comments).delete(mine);
        assertThatThrownBy(() -> service.deleteComment("teacher", "s1", "theirs")).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.deleteComment("teacher", "s1", "elsewhere")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void textIsReadFromStorageOnlyForSmallTextFiles() {
        when(storage.readTextObject("k")).thenReturn("class Main {}");
        assertThat(service.readAttachmentText("teacher", "s1", "f1").content()).isEqualTo("class Main {}");

        attachment.setFileSize(SubmissionFiles.MAX_TEXT_BYTES + 1);
        assertCode(ErrorCode.ATTACHMENT_TOO_LARGE);
        attachment.setFileSize(null);
        assertCode(ErrorCode.ATTACHMENT_TOO_LARGE);
        attachment.setFileName("photo.png");
        assertCode(ErrorCode.ATTACHMENT_NOT_TEXT);
    }

    @Test
    void textTypesAreRecognisedByContentTypeOrName() {
        assertThat(SubmissionFiles.isTextType(null, "TEXT/plain")).isTrue();
        assertThat(SubmissionFiles.isTextType("x", "application/json")).isTrue();
        assertThat(SubmissionFiles.isTextType("Dockerfile", null)).isTrue();
        assertThat(SubmissionFiles.isTextType("a.YML", null)).isTrue();
        assertThat(SubmissionFiles.isTextType(null, null)).isFalse();
        assertThat(SubmissionFiles.isTextReadable(attachment)).isTrue();
        attachment.setFileSize(null);
        assertThat(SubmissionFiles.isTextReadable(attachment)).isFalse();
    }

    private void assertCode(ErrorCode code) {
        assertThatThrownBy(() -> service.readAttachmentText("teacher", "s1", "f1"))
                .isInstanceOf(BadRequestException.class).extracting("errorCode").isEqualTo(code);
    }
}
