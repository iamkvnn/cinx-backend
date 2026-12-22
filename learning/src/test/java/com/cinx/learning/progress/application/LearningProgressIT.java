package com.cinx.learning.progress.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.catalog.application.ICourseService;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.catalog.application.ISectionService;
import com.cinx.learning.catalog.application.command.CreateLessonCommand;
import com.cinx.learning.catalog.application.command.CreateSectionCommand;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.application.ICourseDraftService;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.engagement.application.IStreakService;
import com.cinx.learning.learningpath.application.ILearningPathService;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.progress.domain.CourseProgress;
import com.cinx.learning.progress.domain.CourseProgressRepository;
import com.cinx.learning.progress.domain.LearningItemProgress;
import com.cinx.learning.progress.domain.LearningItemProgressRepository;
import com.cinx.learning.shared.domain.CoursePublishStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.wardrobe.application.IOwlWardrobeService;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A learner's progress through a published course on real MySQL: one row per lesson, a completion counted once, the
 * course closing when the last lesson does, and a manual "done" only for articles. Streak, wardrobe, daily goal and
 * learning paths belong to other features and are mocked. The course owner plays the learner, who can read the course.
 */
@Transactional
class LearningProgressIT extends AbstractMySqlContainerTest {
    @MockBean IStreakService streaks;
    @MockBean IOwlWardrobeService wardrobe;
    @MockBean IDailyGoalService dailyGoals;
    @MockBean ILearningPathService paths;

    @Autowired ILearningProgressService progress;
    @Autowired com.cinx.learning.catalog.application.ICourseCollaborationService collaboration;
    @Autowired CourseRepository courses;
    @Autowired ICourseDraftService drafts;
    @Autowired ICourseService courseService;
    @Autowired ISectionService sections;
    @Autowired ILessonService lessons;
    @Autowired CourseProgressRepository courseProgress;
    @Autowired LearningItemProgressRepository itemProgress;
    @Autowired EntityManager em;

    private String learner;
    private String courseId;
    private String article;
    private String video;
    private String quiz;

    @BeforeEach
    void aPublishedCourseWithThreeLessons() {
        learner = "teacher-" + UUID.randomUUID();
        org.mockito.Mockito.when(instructors.getInstructorsByIds(org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(com.cinx.common.dto.ApiResponse.success("ok", List.of()));
        SecurityContextHolder.getContext().setAuthentication(authenticated(learner));
        Course course = new Course();
        course.setTitle("progress-" + UUID.randomUUID());
        course.setDescription("progress");
        course.setStatus(CourseStatus.DRAFT);
        course.setPrice(new BigDecimal("100000"));
        course.setDuration(30L);
        course.setHasCertificate(false);
        course.setInstructorId(learner);
        course = courses.save(course);
        courseId = course.getId();
        collaboration.initializeOwner(courseId, learner);
        drafts.getOrCreateDraft(course);
        String section = sections.createSection(learner, courseId, new CreateSectionCommand("S", null, 10L, false)).id();
        article = lesson(section, "article", LessonType.ARTICLE);
        video = lesson(section, "video", LessonType.VIDEO);
        quiz = lesson(section, "quiz", LessonType.QUIZ);
        Course toApprove = courses.findById(courseId).orElseThrow();
        toApprove.setPublishStatus(CoursePublishStatus.WAITING_APPROVAL);
        courses.save(toApprove);
        courseService.approveCourse(courseId);
        flushAndClear();
    }

    private static TestingAuthenticationToken authenticated(String user) {
        TestingAuthenticationToken token = new TestingAuthenticationToken(user, "n/a");
        token.setAuthenticated(true);
        return token;
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @Tag("TC-LRN-03-01")
    void courseProgressHasOneRowPerLessonAndAskingTwiceAddsNothing() {
        progress.createCourseProgress(learner, courseId);
        progress.createCourseProgress(learner, courseId);
        flushAndClear();

        CourseProgress course = courseProgress.findByUserIdAndCourseId(learner, courseId).orElseThrow();
        assertThat(course.getTotalItems()).isEqualTo(3);
        assertThat(course.getCompletedItems()).isZero();
        assertThat(course.getIsCompleted()).isFalse();
        assertThat(itemProgress.findAllByUserIdAndCourseId(learner, courseId)).extracting(LearningItemProgress::getItemId)
                .containsExactlyInAnyOrder(article, video, quiz);
    }

    @Test
    @Tag("TC-GAM-02-01")
    void completingALessonCountsOnceEvenWhenTheSameUpdateIsSentAgain() {
        progress.createCourseProgress(learner, courseId);
        flushAndClear();

        var first = progress.updateLearningItemProgress(learner, video, new UpdateLearningItemCommand(true, true, 8.0));
        var again = progress.updateLearningItemProgress(learner, video, new UpdateLearningItemCommand(true, true, 8.0));
        flushAndClear();

        assertThat(first.completedTransition()).isTrue();
        assertThat(again.completedTransition()).isFalse();
        assertThat(courseProgress.findByUserIdAndCourseId(learner, courseId).orElseThrow().getCompletedItems()).isEqualTo(1);
        assertThat(itemProgress.findAllByUserIdAndCourseId(learner, courseId))
                .filteredOn(item -> item.getItemId().equals(video)).singleElement()
                .satisfies(item -> {
                    assertThat(item.getIsCompleted()).isTrue();
                    assertThat(item.getScore()).isEqualTo(8.0);
                    assertThat(item.getCompletedAt()).isNotNull();
                });
        verify(streaks, times(1)).updateStreakOnActivity(learner);
    }

    @Test
    @Tag("TC-LRN-04-04")
    void theCourseClosesOnlyWhenTheLastLessonIsDone() {
        progress.createCourseProgress(learner, courseId);
        flushAndClear();

        var afterTwo = List.of(
                progress.updateLearningItemProgress(learner, article, new UpdateLearningItemCommand(true, true, 10.0)),
                progress.updateLearningItemProgress(learner, video, new UpdateLearningItemCommand(true, true, 10.0)));
        flushAndClear();
        assertThat(afterTwo).noneMatch(LearningItemProgressUpdateResult::courseCompletedTransition);
        assertThat(courseProgress.findByUserIdAndCourseId(learner, courseId).orElseThrow().getIsCompleted()).isFalse();

        var last = progress.updateLearningItemProgress(learner, quiz, new UpdateLearningItemCommand(true, true, 9.0));
        flushAndClear();

        assertThat(last.courseCompletedTransition()).isTrue();
        CourseProgress done = courseProgress.findByUserIdAndCourseId(learner, courseId).orElseThrow();
        assertThat(done.getIsCompleted()).isTrue();
        assertThat(done.getCompletedItems()).isEqualTo(3);
        assertThat(done.getCompletionTime()).isNotNull();
    }

    @Test
    @Tag("TC-LRN-04-04")
    void aLessonCompletedButNotPassedDoesNotPassTheCourse() {
        progress.createCourseProgress(learner, courseId);
        progress.updateLearningItemProgress(learner, article, new UpdateLearningItemCommand(true, true, 10.0));
        progress.updateLearningItemProgress(learner, video, new UpdateLearningItemCommand(true, true, 10.0));

        var last = progress.updateLearningItemProgress(learner, quiz, new UpdateLearningItemCommand(true, false, 2.0));
        flushAndClear();

        assertThat(last.passedTransition()).isFalse();
        assertThat(last.coursePassedTransition()).isFalse();
        assertThat(courseProgress.findByUserIdAndCourseId(learner, courseId).orElseThrow().getIsPassed()).isFalse();
    }

    @Test
    @Tag("TC-LRN-04-04")
    void anUnknownLessonOrALearnerWithoutProgressIsNotFound() {
        progress.createCourseProgress(learner, courseId);
        flushAndClear();

        assertThatThrownBy(() -> progress.updateLearningItemProgress(learner, "no-such-lesson", new UpdateLearningItemCommand(true, true, 1.0)))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> progress.updateLearningItemProgress("nobody-" + UUID.randomUUID(), article, new UpdateLearningItemCommand(true, true, 1.0)))
                .isInstanceOf(NotFoundException.class);
        assertThat(courseProgress.findByUserIdAndCourseId(learner, courseId).orElseThrow().getCompletedItems()).isZero();
    }

    @Test
    @Tag("TC-LRN-04-04")
    void onlyAnArticleCanBeMarkedDoneByHand() {
        progress.createCourseProgress(learner, courseId);
        flushAndClear();

        progress.completeArticleItem(learner, article);
        assertThatThrownBy(() -> progress.completeArticleItem(learner, video))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.LESSON_TYPE_INVALID);
        flushAndClear();

        assertThat(itemProgress.findAllByUserIdAndCourseId(learner, courseId)).filteredOn(LearningItemProgress::getIsCompleted)
                .extracting(LearningItemProgress::getItemId).containsExactly(article);
        verify(dailyGoals, times(1)).recordLessonCompleted(eq(learner), any());
    }

    private String lesson(String sectionId, String title, LessonType type) {
        String id = lessons.createLesson(learner, courseId, sectionId,
                new CreateLessonCommand(title, 5L, type, false, null, false)).id();
        flushAndClear();
        return id;
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
