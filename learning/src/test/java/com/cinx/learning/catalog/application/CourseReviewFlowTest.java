package com.cinx.learning.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.notificationprojection.application.InstructorWorkNotifier;
import com.cinx.learning.notificationprojection.application.InstructorWorkKind;
import com.cinx.learning.catalog.application.command.CreateCourseCommand;
import com.cinx.learning.catalog.application.command.RejectCourseCommand;
import com.cinx.learning.catalog.application.mapper.CourseMapper;
import com.cinx.learning.catalog.application.query.CourseReadiness;
import com.cinx.learning.catalog.domain.CategoryRepository;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraft;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.RejectCourseReasonRepository;
import com.cinx.learning.shared.domain.CoursePublishStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The demo path of a course: an instructor submits, an admin approves or rejects. */
class CourseReviewFlowTest {

    private final CourseRepository courses = mock(CourseRepository.class);
    private final RejectCourseReasonRepository rejectReasons = mock(RejectCourseReasonRepository.class);
    private final ICourseReviewNoteService notes = mock(ICourseReviewNoteService.class);
    private final ICourseDraftService drafts = mock(ICourseDraftService.class);
    private final ICourseReadinessService readiness = mock(ICourseReadinessService.class);
    private final InstructorDirectory directory = mock(InstructorDirectory.class);
    private final ICourseAccessService access = mock(ICourseAccessService.class);
    private final CourseMapper mapper = mock(CourseMapper.class);
    private final CourseEvents events = mock(CourseEvents.class);
    private final InstructorWorkNotifier instructorWork = mock(InstructorWorkNotifier.class);
    private CourseService service;

    @BeforeEach
    void setUp() {
        service = new CourseService(courses, rejectReasons, notes, mock(CategoryRepository.class), drafts, readiness, directory,
                access, mapper, events, mock(CourseRecommendationPublisher.class), mock(ICourseCollaborationService.class),
                instructorWork, Clock.fixed(Instant.parse("2026-12-20T03:00:00Z"), ZoneOffset.UTC));
        lenient().when(directory.getInstructorsByIds(any())).thenReturn(new ApiResponse<>(true, "ok", List.of()));
        lenient().when(courses.save(any(Course.class))).thenAnswer(call -> call.getArgument(0));
    }

    private Course course(CoursePublishStatus publish, CourseStatus status) {
        Course course = new Course();
        course.setId("c1");
        course.setTitle("Java");
        course.setInstructorId("i1");
        course.setPublishStatus(publish);
        course.setStatus(status);
        when(courses.findById("c1")).thenReturn(Optional.of(course));
        return course;
    }

    @Test
    @Tag("TC-ADM-03-01")
    void approvingACourseWaitingForApprovalPublishesItAndAnnouncesIt() {
        Course course = course(CoursePublishStatus.WAITING_APPROVAL, CourseStatus.DRAFT);

        service.approveCourse("c1");

        assertThat(course.getStatus()).isEqualTo(CourseStatus.PUBLISHED);
        assertThat(course.getPublishStatus()).isEqualTo(CoursePublishStatus.PUBLISHED);
        assertThat(course.getPublishedAt()).isNotNull();
        verify(drafts).approveDraft(course);
        verify(events).publishCourseContentPublishedEvent(any());
    }

    @Test
    @Tag("TC-ADM-03-02")
    void aCourseThatIsNotWaitingForApprovalCannotBeApprovedOrRejected() {
        course(CoursePublishStatus.PUBLISHED, CourseStatus.PUBLISHED);

        assertThatThrownBy(() -> service.approveCourse("c1")).isInstanceOfSatisfying(BadRequestException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COURSE_STATUS_INVALID));
        assertThatThrownBy(() -> service.rejectCourse("c1", new RejectCourseCommand("no", List.of()))).isInstanceOfSatisfying(
                BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COURSE_STATUS_INVALID));
        verify(events, never()).publishCourseContentPublishedEvent(any());
    }

    @Test
    @Tag("TC-ADM-03-03")
    void aRejectionNeedsAReasonOrReviewNotesAndOtherwiseSendsThemBack() {
        Course course = course(CoursePublishStatus.WAITING_APPROVAL, CourseStatus.DRAFT);
        when(drafts.findDraft(course)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.rejectCourse("c1", new RejectCourseCommand("  ", List.of()))).isInstanceOfSatisfying(
                BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.REVIEW_NOTES_OR_REASON_REQUIRED));

        service.rejectCourse("c1", new RejectCourseCommand("Missing lessons", List.of("n1")));

        assertThat(course.getPublishStatus()).isEqualTo(CoursePublishStatus.REJECTED);
        verify(notes).send("c1", List.of("n1"));
        verify(instructorWork).notify(InstructorWorkKind.COURSE_REJECTED, "c1", null);
    }

    @Test
    @Tag("TC-STU-01-01")
    void anInstructorWhoIsNotVerifiedCannotCreateACourse() {
        when(directory.isInstructorVerified("u1")).thenReturn(new ApiResponse<>(true, "ok", false));

        assertThatThrownBy(() -> service.createCourse("u1", mock(CreateCourseCommand.class))).isInstanceOfSatisfying(
                ForbiddenException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INSTRUCTOR_NOT_VERIFIED));
        verify(courses, never()).save(any());
    }

    @Test
    @Tag("TC-STU-03-01")
    void aCourseThatIsNotReadyIsNotSubmittedAndListsWhatIsMissing() {
        Course course = course(null, CourseStatus.DRAFT);
        when(drafts.findDraft(course)).thenReturn(Optional.of(new CourseDraft()));
        when(readiness.check(course)).thenReturn(new CourseReadiness(false, 0, 0, List.of()));

        assertThatThrownBy(() -> service.submitCourse("i1", "c1")).isInstanceOfSatisfying(BadRequestException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COURSE_NOT_READY));
        assertThat(course.getPublishStatus()).isNull();
        verify(events, never()).publishCourseApprovalRequestedEvent(any());
    }
}
