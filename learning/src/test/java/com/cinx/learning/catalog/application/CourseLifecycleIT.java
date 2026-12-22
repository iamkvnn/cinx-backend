package com.cinx.learning.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.command.CreateCourseCommand;
import com.cinx.learning.catalog.application.command.RejectCourseCommand;
import com.cinx.learning.catalog.application.command.UpdateCourseCommand;
import com.cinx.learning.catalog.application.query.CourseReadiness;
import com.cinx.learning.catalog.application.query.CourseView;
import com.cinx.learning.catalog.domain.Category;
import com.cinx.learning.catalog.domain.CategoryRepository;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseDraftRepository;
import com.cinx.learning.catalog.domain.CourseInstructorMembershipRepository;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.shared.domain.CoursePublishStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A course from creation to archive on real MySQL: who may create one, what an edit changes in the course and in its
 * draft, what stops a submit, and the review and archive moves. The user service is mocked; everything else is real.
 */
@Transactional
class CourseLifecycleIT extends AbstractMySqlContainerTest {

    @Autowired ICourseService courseService;
    @Autowired CourseRepository courses;
    @Autowired CourseDraftRepository drafts;
    @Autowired CourseInstructorMembershipRepository memberships;
    @Autowired CategoryRepository categories;
    @Autowired EntityManager em;

    private String teacher;
    private String categoryId;

    @BeforeEach
    void aVerifiedInstructorAndACategory() {
        teacher = "teacher-" + UUID.randomUUID();
        when(instructors.isInstructorVerified(anyString())).thenReturn(ApiResponse.success("ok", true));
        when(instructors.getInstructorsByIds(org.mockito.ArgumentMatchers.anyList())).thenReturn(ApiResponse.success("ok", List.of()));
        when(instructors.isInstructorVerified(org.mockito.ArgumentMatchers.startsWith("stranger-")))
                .thenReturn(ApiResponse.success("ok", false));
        Category category = new Category();
        category.setName("cat-" + UUID.randomUUID());
        categoryId = categories.save(category).getId();
        flushAndClear();
    }

    @Test
    @Tag("TC-STU-01-02")
    void aVerifiedInstructorCreatesACourseWithAnOwnerAndADraftOfTheSameContent() {
        CourseView created = courseService.createCourse(teacher, create("Python co ban"));
        flushAndClear();

        Course stored = courses.findById(created.id()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(CourseStatus.DRAFT);
        assertThat(stored.getPublishStatus()).isNull();
        assertThat(stored.getInstructorId()).isEqualTo(teacher);
        assertThat(stored.getEnrollmentCount()).isZero();
        assertThat(drafts.findByCourse(created.id()).orElseThrow().getTitle()).isEqualTo("Python co ban");
        assertThat(memberships.findByCourseIdAndInstructorId(created.id(), teacher)).isPresent();
        assertThat(memberships.findByCourseIdOrderByCreatedAtAsc(created.id())).hasSize(1);
    }

    @Test
    @Tag("TC-STU-01-01")
    void anInstructorWhoIsNotVerifiedCannotCreateAndNothingIsStored() {
        String stranger = "stranger-" + UUID.randomUUID();

        assertThatThrownBy(() -> courseService.createCourse(stranger, create("Nope")))
                .isInstanceOf(ForbiddenException.class)
                .extracting(e -> ((ForbiddenException) e).getErrorCode()).isEqualTo(ErrorCode.INSTRUCTOR_NOT_VERIFIED);
        flushAndClear();

        assertThat(courseService.getCourseIdsByInstructor(stranger)).isEmpty();
    }

    @Test
    @Tag("TC-STU-01-03")
    void editingADraftCourseChangesTheCourseAndItsDraftTogetherAndKeepsOneDraft() {
        String id = courseService.createCourse(teacher, create("Before")).id();
        flushAndClear();

        courseService.updateCourse(teacher, id, update("After", "new description"));
        courseService.updateCourse(teacher, id, update("After again", "new description"));
        flushAndClear();

        assertThat(courses.findById(id).orElseThrow().getTitle()).isEqualTo("After again");
        assertThat(drafts.findByCourse(id).orElseThrow().getTitle()).isEqualTo("After again");
        assertThat(memberships.findByCourseIdOrderByCreatedAtAsc(id)).hasSize(1);
    }

    @Test
    @Tag("TC-STU-01-03")
    void editingAPublishedCourseChangesOnlyTheDraftUntilItIsApproved() {
        String id = publishedCourse("Live title");

        courseService.updateCourse(teacher, id, update("Next title", "next description"));
        flushAndClear();

        assertThat(courses.findById(id).orElseThrow().getTitle()).isEqualTo("Live title");
        assertThat(drafts.findByCourse(id).orElseThrow().getTitle()).isEqualTo("Next title");
    }

    @Test
    @Tag("TC-STU-01-03")
    void anotherInstructorCannotEditACourseTheyDoNotTeach() {
        String id = courseService.createCourse(teacher, create("Mine")).id();
        flushAndClear();

        assertThatThrownBy(() -> courseService.updateCourse("other-" + UUID.randomUUID(), id, update("Stolen", "x")))
                .isInstanceOf(ForbiddenException.class);
        flushAndClear();

        assertThat(courses.findById(id).orElseThrow().getTitle()).isEqualTo("Mine");
    }

    @Test
    @Tag("TC-STU-03-01")
    void aCourseWithNoLessonsOrCoverIsNotReadyAndSubmitLeavesItUntouched() {
        String id = courseService.createCourse(teacher, create("Empty")).id();
        flushAndClear();

        CourseReadiness readiness = courseService.getReadiness(teacher, id);
        assertThat(readiness.ready()).isFalse();
        assertThat(readiness.problems()).extracting(CourseReadiness.Problem::code)
                .contains(CourseReadiness.ProblemCode.NO_LESSON, CourseReadiness.ProblemCode.COVER_MISSING);

        assertThatThrownBy(() -> courseService.submitCourse(teacher, id))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.COURSE_NOT_READY);
        flushAndClear();

        assertThat(courses.findById(id).orElseThrow().getPublishStatus()).isNull();
    }

    @Test
    @Tag("TC-ADM-03-02")
    void aCourseNotWaitingForApprovalCannotBeWithdrawnApprovedOrRejected() {
        String id = courseService.createCourse(teacher, create("Idle")).id();
        flushAndClear();

        assertThat(codeOf(() -> courseService.withdrawCourse(teacher, id))).isEqualTo(ErrorCode.COURSE_NOT_IN_REVIEW);
        assertThat(codeOf(() -> courseService.approveCourse(id))).isEqualTo(ErrorCode.COURSE_STATUS_INVALID);
        assertThat(codeOf(() -> courseService.rejectCourse(id, new RejectCourseCommand("because", List.of()))))
                .isEqualTo(ErrorCode.COURSE_STATUS_INVALID);
    }

    @Test
    @Tag("TC-ADM-03-03")
    void aRejectionNeedsAReasonAndIsReadableByTheTeamAfterwards() {
        String id = waitingCourse("Under review");

        assertThat(codeOf(() -> courseService.rejectCourse(id, new RejectCourseCommand("   ", List.of()))))
                .isEqualTo(ErrorCode.REVIEW_NOTES_OR_REASON_REQUIRED);
        flushAndClear();
        assertThat(courses.findById(id).orElseThrow().getPublishStatus()).isEqualTo(CoursePublishStatus.WAITING_APPROVAL);

        courseService.rejectCourse(id, new RejectCourseCommand("  Add a cover image  ", List.of()));
        flushAndClear();

        assertThat(courses.findById(id).orElseThrow().getPublishStatus()).isEqualTo(CoursePublishStatus.REJECTED);
        assertThat(courseService.getRejectReason(teacher, id).reason()).isEqualTo("Add a cover image");
    }

    @Test
    @Tag("TC-STU-03-02")
    void withdrawingTakesACourseOutOfReviewAndItCanBeSentAgainOnlyAfterFixing() {
        String id = waitingCourse("Withdraw me");

        courseService.withdrawCourse(teacher, id);
        flushAndClear();

        Course stored = courses.findById(id).orElseThrow();
        assertThat(stored.getPublishStatus()).isNull();
        assertThat(stored.getSubmittedAt()).isNull();
        assertThat(codeOf(() -> courseService.approveCourse(id))).isEqualTo(ErrorCode.COURSE_STATUS_INVALID);
    }

    @Test
    @Tag("TC-STU-03-02")
    void aCourseWaitingForApprovalCannotBeEditedByItsTeacher() {
        String id = waitingCourse("Locked");

        assertThatThrownBy(() -> courseService.updateCourse(teacher, id, update("Changed", "x")))
                .isInstanceOf(ForbiddenException.class)
                .extracting(e -> ((ForbiddenException) e).getErrorCode()).isEqualTo(ErrorCode.COURSE_WAITING_APPROVAL);
        flushAndClear();

        assertThat(courses.findById(id).orElseThrow().getTitle()).isEqualTo("Locked");
    }

    @Test
    @Tag("TC-ADM-03-02")
    void onlyAPublishedCourseCanBeArchivedAndAnArchivedOneCanBeRestoredButNotEdited() {
        String draft = courseService.createCourse(teacher, create("Not live")).id();
        flushAndClear();
        assertThat(codeOf(() -> courseService.archiveCourse(teacher, draft))).isEqualTo(ErrorCode.COURSE_STATUS_INVALID);

        String live = publishedCourse("Live");
        courseService.archiveCourse(teacher, live);
        flushAndClear();
        Course archived = courses.findById(live).orElseThrow();
        assertThat(archived.getStatus()).isEqualTo(CourseStatus.ARCHIVED);
        assertThat(archived.getArchivedAt()).isNotNull();
        assertThatThrownBy(() -> courseService.updateCourse(teacher, live, update("Edited", "x")))
                .isInstanceOf(ForbiddenException.class);
        assertThat(codeOf(() -> courseService.archiveCourse(teacher, live))).isEqualTo(ErrorCode.COURSE_STATUS_INVALID);

        courseService.unarchiveCourse(teacher, live);
        flushAndClear();
        Course restored = courses.findById(live).orElseThrow();
        assertThat(restored.getStatus()).isEqualTo(CourseStatus.PUBLISHED);
        assertThat(restored.getArchivedAt()).isNull();
    }

    private String publishedCourse(String title) {
        String id = courseService.createCourse(teacher, create(title)).id();
        flushAndClear();
        Course course = courses.findById(id).orElseThrow();
        course.setStatus(CourseStatus.PUBLISHED);
        course.setPublishStatus(CoursePublishStatus.PUBLISHED);
        courses.save(course);
        flushAndClear();
        return id;
    }

    private String waitingCourse(String title) {
        String id = courseService.createCourse(teacher, create(title)).id();
        flushAndClear();
        Course course = courses.findById(id).orElseThrow();
        course.setPublishStatus(CoursePublishStatus.WAITING_APPROVAL);
        course.setSubmittedAt(java.time.LocalDateTime.now());
        courses.save(course);
        flushAndClear();
        return id;
    }

    private CreateCourseCommand create(String title) {
        return new CreateCourseCommand(title, "A description", categoryId, new BigDecimal("199000"), null, false, 60L, false, null);
    }

    private UpdateCourseCommand update(String title, String description) {
        return new UpdateCourseCommand(title, description, categoryId, new BigDecimal("199000"), null, false, 60L, false, null,
                List.of(), false);
    }

    private ErrorCode codeOf(Runnable action) {
        try {
            action.run();
        } catch (BadRequestException refused) {
            return refused.getErrorCode();
        }
        throw new AssertionError("The call was accepted");
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
