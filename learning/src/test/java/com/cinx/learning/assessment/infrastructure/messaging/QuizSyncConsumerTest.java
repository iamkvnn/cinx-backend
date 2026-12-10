package com.cinx.learning.assessment.infrastructure.messaging;

import com.cinx.learning.assessment.application.QuizScoreAggregator;
import com.cinx.learning.assessment.application.QuizSnapshotBuilder;
import com.cinx.learning.assessment.application.evaluator.IQuestionEvaluator;
import com.cinx.learning.assessment.application.evaluator.QuestionEvaluatorFactory;
import com.cinx.learning.assessment.domain.QuizScoreHistory;
import com.cinx.learning.assessment.domain.QuizScoreHistoryRepository;
import com.cinx.learning.assessment.domain.QuizSession;
import com.cinx.learning.assessment.domain.QuizSessionQuestion;
import com.cinx.learning.assessment.domain.QuizSessionQuestionRepository;
import com.cinx.learning.assessment.domain.QuizSessionRepository;
import com.cinx.learning.assessment.domain.QuizSessionSubmission;
import com.cinx.learning.assessment.domain.QuizSessionSubmissionRepository;
import com.cinx.learning.assessment.infrastructure.messaging.event.QuizSyncEvent;
import com.cinx.learning.courseview.application.query.QuizQuestionView;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.LearningItemProgressUpdateResult;
import com.cinx.learning.shared.domain.QuizSessionStatus;
import com.cinx.learning.shared.domain.ScoringMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QuizSyncConsumerTest {
    @Mock private QuizScoreAggregator quizScoreAggregator;
    @Mock private QuizSnapshotBuilder snapshotBuilder;
    @Mock private QuestionEvaluatorFactory evaluatorFactory;
    @Mock private IQuestionEvaluator evaluator;
    @Mock private QuizSessionQuestionRepository questionRepository;
    @Mock private QuizSessionSubmissionRepository submissionRepository;
    @Mock private QuizSessionRepository sessionRepository;
    @Mock private QuizScoreHistoryRepository historyRepository;
    @Mock private ILearningProgressService progressService;
    @Mock private IDailyGoalService dailyGoalService;
    @Mock private TransactionOperations transactions;

    private QuizSyncConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new QuizSyncConsumer(quizScoreAggregator, snapshotBuilder, evaluatorFactory, questionRepository,
                submissionRepository, sessionRepository, historyRepository, progressService, dailyGoalService, transactions);
        when(transactions.execute(any())).thenAnswer(inv ->
                ((org.springframework.transaction.support.TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
    }

    /** One graded session whose only question changed its correct answer, so the session is regraded. */
    private void givenGradedSession(double storedScore, double regradedFraction) {
        QuizSessionQuestion row = QuizSessionQuestion.builder()
                .quizSessionId("s1").questionId("q1").correctAnswer("old").build();
        QuizSession session = QuizSession.builder().quizLessonId("lesson").userId("u1").status(QuizSessionStatus.GRADED).build();
        session.setId("s1");
        QuizSessionSubmission submission = QuizSessionSubmission.builder().quizSessionId("s1").score(storedScore).build();

        when(questionRepository.findAllByQuizLessonIdAndQuestionIdIn(any(), any())).thenReturn(List.of(row));
        when(snapshotBuilder.buildCorrectAnswer(any())).thenReturn("new");
        when(sessionRepository.findAllById(any())).thenReturn(List.of(session));
        when(submissionRepository.findAllByQuizSessionIdIn(any())).thenReturn(List.of(submission));
        when(questionRepository.findAllByQuizSessionIdIn(any())).thenReturn(List.of(row));
        when(evaluatorFactory.resolve(any())).thenReturn(evaluator);
        when(evaluator.evaluate(any())).thenReturn(regradedFraction);
        when(progressService.updateLearningItemProgress(any(), any(), any()))
                .thenReturn(new LearningItemProgressUpdateResult(false, false, false, false));
    }

    private QuizSyncEvent event() {
        QuizQuestionView question = new QuizQuestionView("q1", "text", null, null, List.of(), null, false);
        return QuizSyncEvent.builder().quizLessonId("lesson").changeReason("answer fixed")
                .scoringMode(ScoringMode.HIGHEST).questions(List.of(question)).build();
    }

    @Test
    void regradeThatChangesTheScoreWritesOneHistoryRow() {
        givenGradedSession(5.0, 1.0);

        consumer.receiveQuizSyncEvent(event());

        verify(historyRepository).save(any(QuizScoreHistory.class));
    }

    @Test
    void redeliveredRegradeToTheSameScoreWritesNoHistoryRow() {
        givenGradedSession(10.0, 1.0);

        consumer.receiveQuizSyncEvent(event());

        verify(historyRepository, never()).save(any());
    }
}
