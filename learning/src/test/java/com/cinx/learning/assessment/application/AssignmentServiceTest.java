package com.cinx.learning.assessment.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.assessment.application.mapper.AssignmentSubmissionMapper;
import com.cinx.learning.assessment.application.command.GradeSubmissionCommand;
import com.cinx.learning.assessment.domain.AssignmentSubmission;
import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachmentRepository;
import com.cinx.learning.assessment.domain.AssignmentSubmissionRepository;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.progress.application.ILearningProgressService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AssignmentServiceTest {
    @Mock
    private AssignmentSubmissionAttachmentRepository assignmentSubmissionAttachmentRepository;
    @Mock
    private AssignmentSubmissionRepository assignmentSubmissionRepository;
    @Mock
    private AssignmentSubmissionMapper assignmentSubmissionMapper;
    @Mock
    private ILearningProgressService learningProgressService;
    @Mock
    private IDailyGoalService dailyGoalService;
    @Mock
    private AssessmentAuthorization assessmentAuthorization;
    @Mock
    private IAssignmentGradingService gradingService;

    @InjectMocks
    private AssignmentService assignmentService;

    @Test
    void getAssignmentSubmissionsHandsTheSortParameterToTheStore() {
        ArgumentCaptor<PageQuery> query = ArgumentCaptor.forClass(PageQuery.class);
        when(assignmentSubmissionRepository.findAllByAssignmentId(eq("assignment-1"), query.capture()))
                .thenReturn(new PageResult<>(List.of(), 1, 10, 0));

        assignmentService.getAssignmentSubmissions("assignment-1", 1, 10, "{\"submissionTime\":\"ASC\"}");

        assertThat(query.getValue().page()).isEqualTo(1);
        assertThat(query.getValue().size()).isEqualTo(10);
        assertThat(query.getValue().sort()).isEqualTo("{\"submissionTime\":\"ASC\"}");
    }

    @Test
    void scoringGoesThroughGradeWithTheSubmissionsCurrentVersionAndFeedback() {
        AssignmentSubmission submission = AssignmentSubmission.builder().id("s1").assignmentId("a1").userId("u1")
                .feedback("Good work").aiAssisted(true).version(4L).build();
        when(assignmentSubmissionRepository.findById("s1")).thenReturn(Optional.of(submission));
        ArgumentCaptor<GradeSubmissionCommand> command = ArgumentCaptor.forClass(GradeSubmissionCommand.class);

        assignmentService.scoreAssignmentSubmission("teacher", "s1", 7.5);

        verify(gradingService).grade(eq("teacher"), eq("s1"), command.capture());
        assertThat(command.getValue().total()).isEqualTo(7.5);
        assertThat(command.getValue().expectedVersion()).isEqualTo(4L);
        assertThat(command.getValue().feedback()).isEqualTo("Good work");
        assertThat(command.getValue().aiAssisted()).isTrue();
        assertThat(command.getValue().criterionScores()).isEmpty();
        assertThat(command.getValue().adjustments()).isEmpty();
    }

    @Test
    void scoringWithoutAScoreIsRejectedBeforeGrading() {
        assertThatThrownBy(() -> assignmentService.scoreAssignmentSubmission("teacher", "s1", null))
                .isInstanceOf(BadRequestException.class);

        verify(gradingService, never()).grade(eq("teacher"), eq("s1"), org.mockito.ArgumentMatchers.any());
    }
}
