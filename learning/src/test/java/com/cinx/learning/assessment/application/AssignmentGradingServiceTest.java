package com.cinx.learning.assessment.application;

import com.cinx.common.exception.NotFoundException;
import com.cinx.common.exception.ConflictException;
import com.cinx.learning.assessment.application.command.SaveCriteriaCommand;
import com.cinx.learning.assessment.application.query.AssignmentGradingView;
import com.cinx.learning.assessment.domain.AssignmentCriterionRepository;
import com.cinx.learning.assessment.domain.AssignmentSubmissionRepository;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AssignmentGradingServiceTest {
    @Mock
    private LearningAuthorizationService authorizationService;
    @Mock
    private InstructorCourseLookup courseLookup;
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private AssignmentSubmissionRepository submissionRepository;
    @Mock
    private AssignmentCriterionRepository criterionRepository;
    @Mock
    private com.cinx.learning.catalog.application.ObjectStorage s3Service;
    @InjectMocks
    private AssignmentGradingService service;

    @Test
    void cannotRemoveCriteriaAfterGrading() {
        when(submissionRepository.existsByAssignmentIdAndScoreIsNotNull("a1")).thenReturn(true);
        assertThatThrownBy(() -> service.saveCriteria("teacher", "a1", new SaveCriteriaCommand(List.of())))
                .isInstanceOf(ConflictException.class);
        org.mockito.Mockito.verifyNoInteractions(criterionRepository);
    }

    @Test
    void anAssignmentOfACourseNotPublishedYetCanStillBeOpenedForGrading() {
        var draft = new InstructorCourseLookup.LessonRef("a1", "row-1", "Bài tập 1", "Chương 1", "course-1", LessonType.ASSIGNMENT);
        when(courseLookup.lessonsByStableId(List.of("a1"))).thenReturn(Map.of());
        when(courseLookup.unpublishedLesson("a1")).thenReturn(Optional.of(draft));
        lenient().when(catalogLookup.assignmentLesson("row-1")).thenReturn(Optional.empty());
        lenient().when(submissionRepository.findAllByAssignmentId("a1")).thenReturn(List.of());
        lenient().when(criterionRepository.findAllByAssignmentIdOrderByOrderIndexAsc("a1")).thenReturn(List.of());

        AssignmentGradingView view = service.getGrading("author-1", "a1");

        assertThat(view.courseId()).isEqualTo("course-1");
        assertThat(view.submissions()).isEmpty();
    }

    @Test
    void anAssignmentThatExistsNowhereIsNotFound() {
        when(courseLookup.lessonsByStableId(List.of("nope"))).thenReturn(Map.of());
        when(courseLookup.unpublishedLesson("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getGrading("author-1", "nope")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void theAssistantReadsOnlyAPdfOfThatSubmission() {
        var pdf = com.cinx.learning.assessment.domain.AssignmentSubmissionAttachment.builder()
                .fileName("work.pdf").fileSize(10L).fileKey("k1").build();
        pdf.setId("a1");
        var submission = com.cinx.learning.assessment.domain.AssignmentSubmission.builder().attachments(List.of(pdf)).build();
        when(submissionRepository.findById("s1")).thenReturn(Optional.of(submission));
        when(submissionRepository.findById("gone")).thenReturn(Optional.empty());
        when(s3Service.readObject("k1")).thenReturn(Optional.of(new byte[]{1}), Optional.empty());

        assertThat(service.submissionPdf("s1", "a1")).containsExactly(1);
        assertThatThrownBy(() -> service.submissionPdf("s1", "a1")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.submissionPdf("s1", "other")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.submissionPdf("gone", "a1")).isInstanceOf(NotFoundException.class);
    }
}
