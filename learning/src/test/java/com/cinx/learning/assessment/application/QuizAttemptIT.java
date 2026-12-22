package com.cinx.learning.assessment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.paging.PageQuery;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.assessment.application.command.ChooseQuizAnswerCommand;
import com.cinx.learning.assessment.application.command.SubmitQuizSessionCommand;
import com.cinx.learning.assessment.domain.QuizSession;
import com.cinx.learning.assessment.domain.QuizSessionQuestion;
import com.cinx.learning.assessment.domain.QuizSessionQuestionRepository;
import com.cinx.learning.assessment.domain.QuizSessionRepository;
import com.cinx.learning.assessment.domain.QuizSessionSubmissionRepository;
import com.cinx.learning.catalog.application.ICourseDraftService;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.catalog.application.ISectionService;
import com.cinx.learning.catalog.application.command.CreateLessonCommand;
import com.cinx.learning.catalog.application.command.CreateQuizLessonCommand;
import com.cinx.learning.catalog.application.command.CreateQuizOptionCommand;
import com.cinx.learning.catalog.application.command.CreateQuizQuestionCommand;
import com.cinx.learning.catalog.application.command.CreateSectionCommand;
import com.cinx.learning.catalog.domain.Course;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.QuizOption;
import com.cinx.learning.catalog.domain.QuizQuestion;
import com.cinx.learning.catalog.domain.QuizQuestionRepository;
import com.cinx.learning.catalog.domain.ScoringMethod;
import com.cinx.learning.catalog.domain.ScoringMode;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.notificationprojection.application.InstructorWorkNotifier;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.LearningItemProgressUpdateResult;
import com.cinx.learning.review.application.IReviewService;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.shared.domain.QuizQuestionType;
import com.cinx.learning.shared.domain.QuizSessionStatus;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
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
 * A learner's attempts at a quiz, on real MySQL: the attempt limit, one session at a time, grading, essays waiting for
 * the teacher, and an expired session closing itself. The course team reads a draft quiz, so the teacher plays the
 * learner here; progress, daily goal, review and notifications live in other modules and are mocked.
 */
@Transactional
class QuizAttemptIT extends AbstractMySqlContainerTest {
    @MockBean ILearningProgressService progress;
    @MockBean IDailyGoalService dailyGoals;
    @MockBean IReviewService reviews;
    @MockBean InstructorWorkNotifier instructorWork;

    @Autowired com.cinx.learning.catalog.application.ICourseCollaborationService collaboration;
    @Autowired CourseRepository courses;
    @Autowired ICourseDraftService drafts;
    @Autowired ISectionService sections;
    @Autowired ILessonService lessons;
    @Autowired com.cinx.learning.catalog.application.IQuizService quizAuthoring;
    @Autowired com.cinx.learning.assessment.application.QuizService attempts;
    @Autowired QuizQuestionRepository catalogQuestions;
    @Autowired QuizSessionRepository sessions;
    @Autowired QuizSessionQuestionRepository sessionQuestions;
    @Autowired QuizSessionSubmissionRepository submissions;
    @Autowired EntityManager em;

    private String teacher;
    private String courseId;
    private String quizLessonId;

    @BeforeEach
    void aCourseWithAQuizLesson() {
        teacher = "teacher-" + UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(authenticated(teacher));
        when(progress.updateLearningItemProgress(anyString(), anyString(), any()))
                .thenReturn(new LearningItemProgressUpdateResult(false, false, false, false));

        Course course = new Course();
        course.setTitle("attempts-" + UUID.randomUUID());
        course.setDescription("attempts");
        course.setStatus(CourseStatus.DRAFT);
        course.setPrice(new BigDecimal("100000"));
        course.setDuration(30L);
        course.setHasCertificate(false);
        course.setInstructorId(teacher);
        course = courses.save(course);
        courseId = course.getId();
        collaboration.initializeOwner(courseId, teacher);
        drafts.getOrCreateDraft(course);
        String section = sections.createSection(teacher, courseId, new CreateSectionCommand("S", null, 10L, false)).id();
        quizLessonId = lessons.createLesson(teacher, courseId, section,
                new CreateLessonCommand("quiz", 10L, LessonType.QUIZ, false, null, false)).id();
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
    @Tag("TC-LRN-06-01")
    void theAttemptLimitStopsTheNextSessionAndLeavesOneRow() {
        quiz(1, 1, 0, choice("Q1", "a", "b"));

        String first = attempts.createQuizSession(courseId, teacher, quizLessonId).id();
        attempts.submitQuizSession(first, new SubmitQuizSessionCommand(List.of()));
        flushAndClear();

        assertThatThrownBy(() -> attempts.createQuizSession(courseId, teacher, quizLessonId))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_ATTEMPT_LIMIT_REACHED);
        flushAndClear();

        assertThat(sessions.countByQuizLessonIdAndUserId(quizLessonId, teacher)).isEqualTo(1);
    }

    @Test
    @Tag("TC-LRN-06-01")
    void aSecondSessionWhileOneIsOpenIsRefused() {
        quiz(1, 0, 0, choice("Q1", "a", "b"));

        attempts.createQuizSession(courseId, teacher, quizLessonId);
        flushAndClear();

        assertThatThrownBy(() -> attempts.createQuizSession(courseId, teacher, quizLessonId))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_SESSION_ALREADY_IN_PROGRESS);
        flushAndClear();

        assertThat(sessions.countByQuizLessonIdAndUserId(quizLessonId, teacher)).isEqualTo(1);
    }

    @Test
    @Tag("TC-LRN-06-03")
    void aSessionTakesOnlyTheQuestionsPerSessionAndGradesWhatWasAnswered() {
        quiz(2, 0, 0, choice("Q1", "a", "b"), choice("Q2", "c", "d"), choice("Q3", "e", "f"));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();
        flushAndClear();

        List<QuizSessionQuestion> asked = sessionQuestions.findAllByQuizSessionId(session, PageQuery.unpaged()).content();
        assertThat(asked).hasSize(2);
        QuizSessionQuestion right = asked.get(0);
        QuizSessionQuestion wrong = asked.get(1);

        attempts.submitQuizSession(session, new SubmitQuizSessionCommand(List.of(
                new ChooseQuizAnswerCommand(right.getQuestionId(), json(correctOptionId(right))),
                new ChooseQuizAnswerCommand(wrong.getQuestionId(), json(wrongOptionId(wrong))))));
        flushAndClear();

        assertThat(sessions.findById(session).orElseThrow().getStatus()).isEqualTo(QuizSessionStatus.SUBMITTED);
        var submission = submissions.findByQuizSessionId(session).orElseThrow();
        assertThat(submission.getScore()).isEqualTo(5.0);
        assertThat(submission.getTotalCorrectAnswers()).isEqualTo(1);
        List<QuizSessionQuestion> graded = sessionQuestions.findAllByQuizSessionId(session, PageQuery.unpaged()).content();
        assertThat(graded).extracting(QuizSessionQuestion::getScore).containsExactlyInAnyOrder(1.0, 0.0);
    }

    @Test
    @Tag("TC-LRN-06-03")
    void anUnansweredQuestionScoresZeroAndTheSessionStillCloses() {
        quiz(1, 0, 0, choice("Q1", "a", "b"));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();

        attempts.submitQuizSession(session, new SubmitQuizSessionCommand(List.of()));
        flushAndClear();

        assertThat(sessions.findById(session).orElseThrow().getStatus()).isEqualTo(QuizSessionStatus.SUBMITTED);
        assertThat(submissions.findByQuizSessionId(session).orElseThrow().getScore()).isEqualTo(0.0);
    }

    @Test
    @Tag("TC-LRN-06-03")
    void twoAnswersForOneQuestionAreRefusedAndTheSessionStaysOpen() {
        quiz(1, 0, 0, choice("Q1", "a", "b"));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();
        flushAndClear();
        String questionId = sessionQuestions.findAllByQuizSessionId(session, PageQuery.unpaged()).content().get(0).getQuestionId();

        assertThatThrownBy(() -> attempts.submitQuizSession(session, new SubmitQuizSessionCommand(List.of(
                new ChooseQuizAnswerCommand(questionId, "[]"), new ChooseQuizAnswerCommand(questionId, "[]")))))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_ANSWER_INVALID);
        flushAndClear();

        assertThat(sessions.findById(session).orElseThrow().getStatus()).isEqualTo(QuizSessionStatus.IN_PROGRESS);
        assertThat(submissions.findByQuizSessionId(session)).isEmpty();
    }

    @Test
    @Tag("TC-LRN-06-03")
    void aSubmittedSessionCannotBeSubmittedOrAnsweredAgain() {
        quiz(1, 0, 0, choice("Q1", "a", "b"));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();
        flushAndClear();
        String questionId = sessionQuestions.findAllByQuizSessionId(session, PageQuery.unpaged()).content().get(0).getQuestionId();
        attempts.submitQuizSession(session, new SubmitQuizSessionCommand(List.of()));
        flushAndClear();

        assertThatThrownBy(() -> attempts.submitQuizSession(session, new SubmitQuizSessionCommand(List.of())))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_SESSION_NOT_IN_PROGRESS);
        assertThatThrownBy(() -> attempts.chooseQuizSessionQuestion(session, new ChooseQuizAnswerCommand(questionId, "[]")))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_SESSION_NOT_IN_PROGRESS);
        flushAndClear();

        assertThat(submissions.findAllByQuizLessonId(quizLessonId)).hasSize(1);
    }

    @Test
    @Tag("TC-LRN-06-04")
    void anEssayLeavesTheSessionWaitingForTheTeacherAndRecordsNoProgress() {
        quiz(1, 0, 0, new CreateQuizQuestionCommand("Explain", QuizQuestionType.ESSAY, ScoringMethod.ALL_OR_NOTHING,
                List.of(), "model answer", null, false));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();

        attempts.submitQuizSession(session, new SubmitQuizSessionCommand(List.of()));
        flushAndClear();

        assertThat(sessions.findById(session).orElseThrow().getStatus()).isEqualTo(QuizSessionStatus.PENDING_GRADE);
        assertThat(submissions.findByQuizSessionId(session)).isPresent();
        verify(progress, never()).updateLearningItemProgress(anyString(), anyString(), any());
    }

    @Test
    @Tag("TC-LRN-06-02")
    void anExpiredSessionIsClosedByTheSweepWithTheAnswersAlreadySaved() {
        quiz(1, 0, 5, choice("Q1", "a", "b"));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();
        flushAndClear();
        QuizSessionQuestion asked = sessionQuestions.findAllByQuizSessionId(session, PageQuery.unpaged()).content().get(0);
        attempts.chooseQuizSessionQuestion(session, new ChooseQuizAnswerCommand(asked.getQuestionId(), json(correctOptionId(asked))));
        expire(session);
        flushAndClear();

        attempts.autoSubmitExpiredSessions();
        flushAndClear();

        assertThat(sessions.findById(session).orElseThrow().getStatus()).isEqualTo(QuizSessionStatus.SUBMITTED);
        assertThat(submissions.findByQuizSessionId(session).orElseThrow().getScore()).isEqualTo(10.0);
    }

    @Test
    @Tag("TC-LRN-06-02")
    void answeringAnExpiredSessionIsRefusedAndTheSessionIsClosedAnyway() {
        quiz(1, 0, 5, choice("Q1", "a", "b"));
        String session = attempts.createQuizSession(courseId, teacher, quizLessonId).id();
        flushAndClear();
        String questionId = sessionQuestions.findAllByQuizSessionId(session, PageQuery.unpaged()).content().get(0).getQuestionId();
        expire(session);
        flushAndClear();

        assertThatThrownBy(() -> attempts.chooseQuizSessionQuestion(session, new ChooseQuizAnswerCommand(questionId, "[]")))
                .isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.QUIZ_SESSION_EXPIRED);
        flushAndClear();

        assertThat(sessions.findById(session).orElseThrow().getStatus()).isEqualTo(QuizSessionStatus.SUBMITTED);
        assertThat(submissions.findByQuizSessionId(session)).isPresent();
    }

    private void quiz(int perSession, int maxAttempt, int durationMinutes, CreateQuizQuestionCommand... questions) {
        CreateQuizLessonCommand command = new CreateQuizLessonCommand();
        command.setNumberOfQuestionPerQuizSession(perSession);
        command.setMaxAttempt(maxAttempt);
        command.setDuration(durationMinutes);
        command.setScoringMode(ScoringMode.HIGHEST);
        command.setQuestions(List.of(questions));
        quizAuthoring.createQuiz(teacher, courseId, quizLessonId, command);
        flushAndClear();
    }

    private static CreateQuizQuestionCommand choice(String text, String... options) {
        List<CreateQuizOptionCommand> list = new ArrayList<>();
        for (int i = 0; i < options.length; i++) {
            list.add(new CreateQuizOptionCommand(options[i], i == 0, i + 1, null));
        }
        return new CreateQuizQuestionCommand(text, QuizQuestionType.SINGLE_CHOICE, ScoringMethod.ALL_OR_NOTHING, list, null, null, false);
    }

    private String correctOptionId(QuizSessionQuestion asked) {
        return optionsOf(asked).stream().filter(o -> Boolean.TRUE.equals(o.getIsCorrect())).findFirst().orElseThrow().getId();
    }

    private String wrongOptionId(QuizSessionQuestion asked) {
        return optionsOf(asked).stream().filter(o -> !Boolean.TRUE.equals(o.getIsCorrect())).findFirst().orElseThrow().getId();
    }

    private List<QuizOption> optionsOf(QuizSessionQuestion asked) {
        QuizQuestion question = catalogQuestions.findAllByQuizLessonId(quizLessonId).stream()
                .filter(q -> q.getId().equals(asked.getQuestionId())).findFirst().orElseThrow();
        return question.getOptions();
    }

    private void expire(String sessionId) {
        QuizSession session = sessions.findById(sessionId).orElseThrow();
        session.setEndTime(LocalDateTime.now().minusMinutes(1));
        sessions.save(session);
    }

    private static String json(String optionId) {
        return "[\"" + optionId + "\"]";
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
