package com.cinx.learning.assessment.application;

import com.cinx.learning.notificationprojection.application.InstructorWorkNotifier;
import com.cinx.learning.notificationprojection.application.InstructorWorkKind;
import com.cinx.learning.assessment.application.command.CreateAssignmentSubmissionCommand;
import com.cinx.learning.assessment.application.event.AssignmentSubmissionCreatedEvent;
import com.cinx.learning.assessment.application.mapper.AssignmentSubmissionMapper;
import com.cinx.learning.assessment.domain.AssignmentSubmission;
import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachmentRepository;
import com.cinx.learning.assessment.domain.AssignmentSubmissionRepository;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** assignment.submission.created: what the assistant's background grading starts from. */
@ExtendWith(MockitoExtension.class)
class AssignmentSubmissionEventTest {
    private static final Instant NOW = Instant.parse("2026-11-04T08:30:00Z");

    @Mock
    private AssignmentSubmissionAttachmentRepository attachments;
    @Mock
    private AssignmentSubmissionRepository submissions;
    @Mock
    private AssignmentSubmissionMapper mapper;
    @Mock
    private IAssignmentGradingService grading;
    @Mock
    private IDailyGoalService dailyGoals;
    @Mock
    private AssessmentAuthorization authorization;
    @Mock
    private InstructorCourseLookup courseLookup;
    @Mock
    private AssignmentEvents events;
    @Mock
    private InstructorWorkNotifier instructorWork;

    private AssignmentService service;

    @BeforeEach
    void setUp() {
        service = new AssignmentService(attachments, submissions, mapper, grading, dailyGoals, authorization, courseLookup,
                events, instructorWork, Clock.fixed(NOW, ZoneOffset.UTC));
        doReturn(Optional.empty()).when(submissions).findByUserIdAndAssignmentId("learner-1", "asg-stable");
        doAnswer(invocation -> {
            AssignmentSubmission saved = invocation.getArgument(0);
            saved.setId("sub-1");
            return saved;
        }).when(submissions).save(any());
    }

    @Test
    void aSubmissionTellsTheAssistantItsCourseAndLessonButNotTheLearner() {
        doReturn(Map.of("asg-stable", new InstructorCourseLookup.LessonRef("asg-stable", "lesson-7", "Thiết kế lược đồ", "Chương 2", "c1", LessonType.ASSIGNMENT)))
                .when(courseLookup).lessonsByStableId(List.of("asg-stable"));

        service.submitAssignment("learner-1", "asg-stable", new CreateAssignmentSubmissionCommand("CREATE TABLE book (...)", null));

        ArgumentCaptor<AssignmentSubmissionCreatedEvent> sent = ArgumentCaptor.forClass(AssignmentSubmissionCreatedEvent.class);
        verify(events).publishSubmissionCreated(sent.capture());
        AssignmentSubmissionCreatedEvent event = sent.getValue();
        assertThat(event.getSubmissionId()).isEqualTo("sub-1");
        assertThat(event.getAssignmentId()).isEqualTo("asg-stable");
        assertThat(event.getLessonId()).isEqualTo("lesson-7");
        assertThat(event.getCourseId()).isEqualTo("c1");
        assertThat(event.getOccurredAt()).isEqualTo(NOW);
        assertThat(event.getEventId()).isNotBlank();
        assertThat(event.toString()).doesNotContain("learner-1");
    }

    @Test
    void aSubmissionRingsTheInstructorsBellWithTheLessonTitle() {
        doReturn(Map.of("asg-stable", new InstructorCourseLookup.LessonRef("asg-stable", "lesson-7", "Thiết kế lược đồ", "Chương 2", "c1", LessonType.ASSIGNMENT)))
                .when(courseLookup).lessonsByStableId(List.of("asg-stable"));

        service.submitAssignment("learner-1", "asg-stable", new CreateAssignmentSubmissionCommand("text", null));

        verify(instructorWork).notify(InstructorWorkKind.ASSIGNMENT_SUBMITTED, "c1", "Thiết kế lược đồ");
    }

    @Test
    void aSubmissionToALessonTheCatalogNoLongerKnowsSendsNothing() {
        doReturn(Map.of()).when(courseLookup).lessonsByStableId(List.of("asg-stable"));

        service.submitAssignment("learner-1", "asg-stable", new CreateAssignmentSubmissionCommand("text", null));

        verifyNoInteractions(events, instructorWork);
    }
}
