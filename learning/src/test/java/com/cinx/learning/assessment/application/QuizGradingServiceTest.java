package com.cinx.learning.assessment.application;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.assessment.application.command.GradeEssayCommand;
import com.cinx.learning.assessment.application.mapper.QuizSessionMapper;
import com.cinx.learning.assessment.application.query.QuizSessionView;
import com.cinx.learning.assessment.domain.QuizSession;
import com.cinx.learning.assessment.domain.QuizSessionQuestion;
import com.cinx.learning.assessment.domain.QuizSessionQuestionRepository;
import com.cinx.learning.assessment.domain.QuizSessionRepository;
import com.cinx.learning.assessment.domain.QuizSessionSubmission;
import com.cinx.learning.assessment.domain.QuizSessionSubmissionRepository;
import com.cinx.learning.courseview.application.CourseService;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.LearningItemProgressUpdateResult;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.shared.domain.DailyGoalType;
import com.cinx.learning.shared.domain.QuizQuestionType;
import com.cinx.learning.shared.domain.QuizSessionStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QuizGradingServiceTest {
    @Mock
    private QuizScoreAggregator quizScoreAggregator;
    @Mock
    private QuizSessionRepository quizSessionRepository;
    @Mock
    private CourseService courseService;
    @Mock
    private QuizSessionMapper quizSessionMapper;
    @Mock
    private QuizSessionSubmissionRepository quizSessionSubmissionRepository;
    @Mock
    private QuizSessionQuestionRepository quizSessionQuestionRepository;
    @Mock
    private ILearningProgressService learningProgressService;
    @Mock
    private IDailyGoalService dailyGoalService;

    @InjectMocks
    private QuizGradingService quizGradingService;

    @Test
    void gradeEssayMovesSessionToGradedAndRecordsQuizPassedTransition() {
        QuizSession session = session(QuizSessionStatus.PENDING_GRADE);
        QuizSessionQuestion essay = QuizSessionQuestion.builder()
                .quizSessionId("session-1")
                .questionId("essay-1")
                .questionType(QuizQuestionType.ESSAY)
                .score(0.0)
                .build();
        QuizSessionSubmission submission = QuizSessionSubmission.builder()
                .quizSessionId("session-1")
                .score(0.0)
                .build();
        QuizSessionView response = view("session-1", QuizSessionStatus.GRADED, null);

        when(quizSessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(quizSessionQuestionRepository.findAllEssayByQuizSessionId("session-1")).thenReturn(List.of(essay));
        when(quizSessionQuestionRepository.findAllByQuizSessionId(any(), any(PageQuery.class)))
                .thenReturn(new PageResult<>(List.of(essay), 1, 1, 1));
        when(quizSessionSubmissionRepository.findByQuizSessionId("session-1")).thenReturn(Optional.of(submission));
        when(quizSessionSubmissionRepository.save(submission)).thenReturn(submission);
        when(quizScoreAggregator.aggregateScore("course-1", "user-1", "quiz-1")).thenReturn(8.0);
        when(learningProgressService.updateLearningItemProgress(
                "user-1",
                "quiz-1",
                new UpdateLearningItemCommand(true, true, 8.0)))
                .thenReturn(new LearningItemProgressUpdateResult(false, true, false, false));
        when(quizSessionMapper.toDto(session, submission)).thenReturn(response);

        QuizSessionView result = quizGradingService.gradeEssay(
                "session-1",
                new GradeEssayCommand(List.of(new GradeEssayCommand.EssayQuestionScore("essay-1", 8.0))));

        assertThat(session.getStatus()).isEqualTo(QuizSessionStatus.GRADED);
        assertThat(result.status()).isEqualTo(QuizSessionStatus.GRADED);
        // 8.0 on the essay's 0-10 scale is stored as 0.8 of the question, and the submission carries the raw 8.0
        assertThat(essay.getScore()).isEqualTo(0.8);
        assertThat(submission.getScore()).isEqualTo(8.0);
        verify(dailyGoalService).recordProgress("user-1", DailyGoalType.QUIZZES_PASSED, 1);
    }

    private QuizSession session(QuizSessionStatus status) {
        return QuizSession.builder()
                .id("session-1")
                .courseId("course-1")
                .userId("user-1")
                .quizLessonId("quiz-1")
                .startTime(LocalDateTime.now().minusMinutes(10))
                .endTime(LocalDateTime.now().plusMinutes(10))
                .status(status)
                .isReviewAllowed(true)
                .isShowAnswersOnReview(true)
                .build();
    }

    private QuizSessionView view(String id, QuizSessionStatus status, com.cinx.learning.assessment.application.query.QuizSessionSubmissionView submission) {
        return new QuizSessionView(id, "user-1", "quiz-1", LocalDateTime.now().minusMinutes(10), LocalDateTime.now().plusMinutes(10),
                status, true, true, submission);
    }
}
