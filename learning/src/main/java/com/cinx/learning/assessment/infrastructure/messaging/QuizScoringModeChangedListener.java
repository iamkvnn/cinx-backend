package com.cinx.learning.assessment.infrastructure.messaging;

import com.cinx.learning.assessment.application.QuizProgressSync;
import java.util.function.Function;
import com.cinx.learning.assessment.domain.QuizSessionRepository;
import com.cinx.learning.assessment.domain.QuizSession;
import com.cinx.learning.assessment.infrastructure.messaging.event.ScoringModeChangedEvent;
import com.cinx.learning.assessment.domain.QuizSessionSubmission;
import com.cinx.learning.assessment.domain.QuizSessionSubmissionRepository;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.assessment.application.QuizScoreAggregator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class QuizScoringModeChangedListener {
    private final QuizSessionSubmissionRepository quizSessionSubmissionRepository;
    private final QuizSessionRepository quizSessionRepository;
    private final ILearningProgressService learningProgressService;
    private final QuizScoreAggregator quizScoreAggregator;
    private final IDailyGoalService dailyGoalService;
    private final TransactionOperations transactions;

    /**
     * Each learner's progress is recorded in a transaction of its own. A failure is raised after the others are done,
     * so the redelivered event only repeats work that is idempotent.
     */
    @RabbitListener(queues = "learning.quiz.scoring-mode-change.queue", containerFactory = "rabbitListenerContainerFactory")
    public void onScoringModeChanged(ScoringModeChangedEvent event) {
        log.info("Received ScoringModeChangedEvent: quizLessonId={} newScoringMode={}",
                event.quizLessonId(), event.scoringMode());
        List<QuizSessionSubmission> allSubmissions = quizSessionSubmissionRepository.findAllByQuizLessonId(event.quizLessonId());
        Map<String, QuizSession> sessions = quizSessionRepository
                .findAllById(allSubmissions.stream().map(QuizSessionSubmission::getQuizSessionId).distinct().toList()).stream()
                .collect(Collectors.toMap(QuizSession::getId, Function.identity()));
        Map<String, List<QuizSessionSubmission>> submissionsByUser = allSubmissions.stream()
                .collect(Collectors.groupingBy(s -> sessions.get(s.getQuizSessionId()).getUserId()));

        RuntimeException failure = null;
        for (Map.Entry<String, List<QuizSessionSubmission>> entry : submissionsByUser.entrySet()) {
            String userId = entry.getKey();
            List<QuizSessionSubmission> submissions = entry.getValue();

            List<Double> scores = submissions.stream()
                    .map(QuizSessionSubmission::getScore)
                    .toList();

            double newAggregatedScore = quizScoreAggregator.aggregateScore(scores, event.scoringMode());

            try {
                transactions.executeWithoutResult(status ->
                        QuizProgressSync.record(learningProgressService, dailyGoalService, userId, event.quizLessonId(), newAggregatedScore));
            } catch (RuntimeException ex) {
                log.error("Scoring mode change not applied for userId={} quizLessonId={}", userId, event.quizLessonId(), ex);
                failure = ex;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
