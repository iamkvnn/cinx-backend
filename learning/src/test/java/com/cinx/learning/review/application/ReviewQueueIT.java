package com.cinx.learning.review.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.assessment.application.QuizPractice;
import com.cinx.learning.assessment.application.query.PracticeCheckView;
import com.cinx.learning.assessment.application.query.PracticeQuestionView;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.engagement.application.ILearningActivityService;
import com.cinx.learning.engagement.application.IStreakService;
import com.cinx.learning.review.application.command.QuizQuestionResult;
import com.cinx.learning.review.application.query.ReviewAnswerView;
import com.cinx.learning.review.application.query.ReviewTodayView;
import com.cinx.learning.review.domain.ReviewItem;
import com.cinx.learning.review.domain.ReviewItemRepository;
import com.cinx.learning.review.domain.ReviewItemStatus;
import com.cinx.learning.shared.domain.QuizQuestionType;
import com.cinx.learning.shared.domain.ScoringMethod;
import com.cinx.learning.studyplan.application.StudyPlanScheduler;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * The spaced-review queue over real MySQL: which questions enter it, the Leitner boxes on each answer, the daily cap,
 * and an answer retried with the same key. Grading, catalog titles, streak and activity belong to other features and
 * are mocked.
 */
@Transactional
class ReviewQueueIT extends AbstractMySqlContainerTest {
    @MockBean QuizPractice practice;
    @MockBean CatalogLookup catalog;
    @MockBean ILearningActivityService activity;
    @MockBean IStreakService streaks;

    @Autowired ReviewService reviews;
    @Autowired ReviewItemRepository items;
    @Autowired EntityManager em;

    private String user;
    private String course;
    private String lesson;

    @BeforeEach
    void aLearnerWithACourseLesson() {
        user = id("learner");
        course = id("course");
        lesson = id("lesson");
        when(catalog.course(anyString())).thenReturn(Optional.empty());
        when(catalog.readableLessonsByStableId(anyString(), anyString())).thenReturn(List.of());
    }

    @Test
    @Tag("TC-REV-01-01")
    void onlyQuestionsBelowFullMarksEnterTheFirstBoxDueTomorrow() {
        reviews.recordQuizResults(user, course, lesson, List.of(
                new QuizQuestionResult("q-right", 1.0), new QuizQuestionResult("q-wrong", 0.0), new QuizQuestionResult("q-half", 0.5)));
        em.flush();
        em.clear();

        List<ReviewItem> stored = items.findByUserIdAndQuestionIdIn(user, List.of("q-right", "q-wrong", "q-half"));

        assertThat(stored).extracting(ReviewItem::getQuestionId).containsExactlyInAnyOrder("q-wrong", "q-half");
        assertThat(stored).allSatisfy(item -> {
            assertThat(item.getBox()).isEqualTo(1);
            assertThat(item.getDueOn()).isEqualTo(today().plusDays(1));
        });
        assertThat(reviews.dueCount(user, today())).isZero();
        assertThat(reviews.dueCount(user, today().plusDays(1))).isEqualTo(2);
    }

    @Test
    @Tag("TC-REV-01-02")
    void missingAGraduatedQuestionAgainBringsItBackToTheFirstBox() {
        ReviewItem graduated = items.save(due("q1", 5, 0).toBuilder().status(ReviewItemStatus.GRADUATED).build());
        em.flush();
        em.clear();

        reviews.recordQuizResults(user, course, lesson, List.of(new QuizQuestionResult("q1", 0.0), new QuizQuestionResult("q1", 0.0)));
        em.flush();
        em.clear();

        ReviewItem again = items.findByIdAndUserId(graduated.getId(), user).orElseThrow();
        assertThat(again.getStatus()).isEqualTo(ReviewItemStatus.ACTIVE);
        assertThat(again.getBox()).isEqualTo(1);
        assertThat(items.findByUserIdAndQuestionIdIn(user, List.of("q1"))).hasSize(1);
    }

    @Test
    @Tag("TC-REV-03-01")
    void aRightAnswerMovesUpOneBoxAndTheNextDayFollowsTheBoxInterval() {
        ReviewItem item = items.save(due("q1", 2, 0));
        graded("q1", 1.0);

        ReviewAnswerView result = reviews.answer(user, item.getId(), "A", 20, id("key"));

        assertThat(result.correct()).isTrue();
        assertThat(result.box()).isEqualTo(3);
        assertThat(result.nextDueOn()).isEqualTo(today().plusDays(7));
        assertThat(result.graduated()).isFalse();
        verify(streaks).updateStreakOnActivity(user);
        verify(activity).recordActivity(user, course, 20);
    }

    @Test
    @Tag("TC-REV-03-02")
    void aRightAnswerInTheLastBoxGraduatesTheQuestionAndLeavesNoNextDay() {
        ReviewItem item = items.save(due("q1", 5, 0));
        graded("q1", 1.0);

        ReviewAnswerView result = reviews.answer(user, item.getId(), "A", null, id("key"));
        em.flush();
        em.clear();

        assertThat(result.graduated()).isTrue();
        assertThat(result.nextDueOn()).isNull();
        assertThat(items.findByIdAndUserId(item.getId(), user).orElseThrow().getStatus()).isEqualTo(ReviewItemStatus.GRADUATED);
        assertThat(reviews.dueCount(user, today().plusDays(60))).isZero();
        verify(activity, never()).recordActivity(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @Tag("TC-REV-03-02")
    void aWrongOrPartialAnswerStartsOverFromTheFirstBox() {
        ReviewItem item = items.save(due("q1", 4, 0));
        graded("q1", 0.5);

        ReviewAnswerView result = reviews.answer(user, item.getId(), "A", 5, id("key"));

        assertThat(result.correct()).isFalse();
        assertThat(result.box()).isEqualTo(1);
        assertThat(result.nextDueOn()).isEqualTo(today().plusDays(1));
    }

    @Test
    @Tag("TC-REV-03-03")
    void theSameKeyAndAnswerReturnsTheFirstResultWithoutMovingTheScheduleAgain() {
        ReviewItem item = items.save(due("q1", 1, 0));
        graded("q1", 1.0);
        String key = id("key");

        ReviewAnswerView first = reviews.answer(user, item.getId(), "A", null, key);
        em.flush();
        em.clear();
        ReviewAnswerView replay = reviews.answer(user, item.getId(), "A", null, key);
        em.flush();
        em.clear();

        assertThat(replay.box()).isEqualTo(first.box()).isEqualTo(2);
        assertThat(replay.nextDueOn()).isEqualTo(first.nextDueOn());
        assertThat(items.findByIdAndUserId(item.getId(), user).orElseThrow().getBox()).isEqualTo(2);
    }

    @Test
    @Tag("TC-REV-03-03")
    void theSameKeyForAnotherAnswerIsAConflictAndAMissingKeyIsRefused() {
        ReviewItem item = items.save(due("q1", 1, 0));
        graded("q1", 1.0);
        String key = id("key");
        reviews.answer(user, item.getId(), "A", null, key);

        assertThatThrownBy(() -> reviews.answer(user, item.getId(), "B", null, key))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
        assertThatThrownBy(() -> reviews.answer(user, item.getId(), "A", null, " ")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> reviews.answer(user, item.getId(), "A", null, "k".repeat(256))).isInstanceOf(BadRequestException.class);
    }

    @Test
    @Tag("TC-REV-03-01")
    void aQuestionNotDueYetAnotherLearnersQuestionAndAMissingOneAreRefused() {
        ReviewItem tomorrow = items.save(due("q-tomorrow", 1, -1));
        ReviewItem mine = items.save(due("q-mine", 1, 0));
        graded("q-tomorrow", 1.0);
        graded("q-mine", 1.0);

        assertThatThrownBy(() -> reviews.answer(user, tomorrow.getId(), "A", null, id("key"))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> reviews.answer(id("intruder"), mine.getId(), "A", null, id("key"))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> reviews.answer(user, "missing-" + UUID.randomUUID(), "A", null, id("key"))).isInstanceOf(NotFoundException.class);
        verify(streaks, never()).updateStreakOnActivity(any());
    }

    @Test
    @Tag("TC-REV-02-01")
    void theQueueShowsAtMostTwentyQuestionsAndReportsEveryOneDue() {
        Map<String, PracticeQuestionView> questions = new java.util.HashMap<>();
        List<ReviewItem> due = new ArrayList<>();
        for (int i = 0; i < 22; i++) {
            String questionId = "q" + i;
            due.add(due(questionId, 1, 0));
            questions.put(questionId, question(questionId));
        }
        items.saveAll(due);
        when(practice.questions(course, lesson)).thenReturn(Optional.of(questions));

        ReviewTodayView today = reviews.today(user);

        assertThat(today.items()).hasSize(20);
        assertThat(today.dueTotal()).isEqualTo(22);
        assertThat(today.dailyCap()).isEqualTo(20);
    }

    @Test
    @Tag("TC-REV-02-02")
    void aLessonThatCannotBeReadNowKeepsItsQuestionsWhileAQuestionThatNoLongerExistsLeavesTheQueue() {
        items.save(due("q-gone", 1, 0));
        ReviewItem waiting = items.save(due("q-waits", 1, 0).toBuilder().lessonId("locked-lesson").build());
        when(practice.questions(course, lesson)).thenReturn(Optional.of(Map.of()));
        when(practice.questions(course, "locked-lesson")).thenReturn(Optional.empty());

        ReviewTodayView first = reviews.today(user);
        em.flush();
        em.clear();

        assertThat(first.items()).isEmpty();
        assertThat(items.findByIdAndUserId(waiting.getId(), user).orElseThrow().getStatus()).isEqualTo(ReviewItemStatus.ACTIVE);
        assertThat(items.findByUserIdAndQuestionIdIn(user, List.of("q-gone")).get(0).getStatus()).isEqualTo(ReviewItemStatus.RETIRED);
        assertThat(reviews.dueCount(user, today())).isEqualTo(1);
    }

    @Test
    @Tag("TC-REV-05-01")
    void timeSpentOnOneAnswerIsCappedAtFiveMinutes() {
        ReviewItem item = items.save(due("q1", 1, 0));
        graded("q1", 1.0);

        reviews.answer(user, item.getId(), "A", 9999, id("key"));

        verify(activity).recordActivity(eq(user), eq(course), eq(IReviewService.MAX_SECONDS_PER_ANSWER));
    }

    private void graded(String questionId, double score) {
        when(practice.check(eq(course), eq(lesson), eq(questionId), anyString()))
                .thenReturn(Optional.of(new PracticeCheckView(score, "A", "because")));
    }

    /** An active item overdue by this many days: 0 is due today, -1 is due tomorrow. */
    private ReviewItem due(String questionId, int box, int daysOverdue) {
        LocalDate dueOn = today().minusDays(daysOverdue);
        LocalDateTime now = LocalDateTime.now();
        return ReviewItem.builder().id(UUID.randomUUID().toString()).userId(user).courseId(course).lessonId(lesson)
                .questionId(questionId).box(box).dueOn(dueOn).status(ReviewItemStatus.ACTIVE).algorithm("LEITNER_V1")
                .reason(ReviewItem.REASON_QUIZ).createdAt(now).updatedAt(now).build();
    }

    private PracticeQuestionView question(String questionId) {
        return new PracticeQuestionView(questionId, "Question " + questionId, QuizQuestionType.SINGLE_CHOICE,
                ScoringMethod.ALL_OR_NOTHING, List.of());
    }

    private static LocalDate today() {
        return LocalDate.now(StudyPlanScheduler.ZONE);
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
