package com.cinx.learning.assessment.infrastructure.messaging;

import com.cinx.learning.assessment.application.QuizProgressSync;
import com.cinx.learning.assessment.domain.QuizSessionRepository;
import com.cinx.learning.shared.domain.QuizSessionStatus;
import com.cinx.learning.shared.domain.ScoringMode;
import com.cinx.learning.courseview.application.query.QuizQuestionView;
import com.cinx.learning.assessment.infrastructure.messaging.event.QuizSyncEvent;
import com.cinx.learning.assessment.domain.QuizScoreHistory;
import com.cinx.learning.assessment.domain.QuizSession;
import com.cinx.learning.assessment.domain.QuizSessionQuestion;
import com.cinx.learning.assessment.domain.QuizSessionSubmission;
import com.cinx.learning.assessment.domain.QuizScoreHistoryRepository;
import com.cinx.learning.assessment.domain.QuizSessionQuestionRepository;
import com.cinx.learning.assessment.domain.QuizSessionSubmissionRepository;
import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.assessment.application.QuizScoreAggregator;
import com.cinx.learning.assessment.application.QuizSnapshotBuilder;
import com.cinx.learning.assessment.application.evaluator.IQuestionEvaluator;
import com.cinx.learning.assessment.application.evaluator.QuestionEvaluatorFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class QuizSyncConsumer {
    static final int SYNC_CHUNK = 50;

    private final QuizScoreAggregator quizScoreAggregator;
    private final QuizSnapshotBuilder snapshotBuilder;
    private final QuestionEvaluatorFactory questionEvaluatorFactory;
    private final QuizSessionQuestionRepository quizSessionQuestionRepository;
    private final QuizSessionSubmissionRepository quizSessionSubmissionRepository;
    private final QuizSessionRepository quizSessionRepository;
    private final QuizScoreHistoryRepository quizScoreHistoryRepository;
    private final ILearningProgressService learningProgressService;
    private final IDailyGoalService dailyGoalService;
    private final TransactionOperations transactions;

    /**
     * Sessions are synced and regraded in chunks, each chunk in a transaction of its own: a chunk's snapshot rows and its
     * regrades commit together, so a redelivery after a failure finds the finished chunks unchanged and redoes only the rest.
     */
    @RabbitListener(queues = "learning.sync-and-regrade.queue", containerFactory = "rabbitListenerContainerFactory")
    public void receiveQuizSyncEvent(QuizSyncEvent event) {
        log.info("Received QuizSyncEvent: quizLessonId={}, changedQuestions={}",
                event.getQuizLessonId(), event.getQuestions().size());

        Map<String, QuizQuestionView> incomingMap = event.getQuestions().stream()
                .collect(Collectors.toMap(QuizQuestionView::id, q -> q));

        List<String> affectedQuestionIds = new ArrayList<>(incomingMap.keySet());

        List<QuizSessionQuestion> affectedRows = quizSessionQuestionRepository
                .findAllByQuizLessonIdAndQuestionIdIn(event.getQuizLessonId(), affectedQuestionIds);

        if (affectedRows.isEmpty()) {
            log.info("No QuizSessionQuestion rows found for affected questions in quizLessonId={}",
                    event.getQuizLessonId());
            return;
        }

        Map<String, List<QuizSessionQuestion>> rowsBySession = new LinkedHashMap<>();
        for (QuizSessionQuestion row : affectedRows) {
            rowsBySession.computeIfAbsent(row.getQuizSessionId() == null ? "" : row.getQuizSessionId(), id -> new ArrayList<>()).add(row);
        }

        int regradeCount = 0;
        RuntimeException failure = null;
        List<String> sessionIds = new ArrayList<>(rowsBySession.keySet());
        for (int from = 0; from < sessionIds.size(); from += SYNC_CHUNK) {
            List<String> chunk = sessionIds.subList(from, Math.min(sessionIds.size(), from + SYNC_CHUNK));
            try {
                Integer regraded = transactions.execute(status -> syncChunk(event, incomingMap, rowsBySession, chunk));
                regradeCount += regraded == null ? 0 : regraded;
            } catch (RuntimeException ex) {
                log.error("Quiz sync failed for a chunk of {} sessions of quizLessonId={}", chunk.size(), event.getQuizLessonId(), ex);
                failure = ex;
            }
        }
        if (failure != null) {
            throw failure;
        }
        log.info("Quiz sync complete for quizLessonId={}: {} QuizSessionQuestion rows updated, {} sessions regraded.",
                event.getQuizLessonId(), affectedRows.size(), regradeCount);
    }

    /** Applies the new snapshot to the chunk's rows and regrades the sessions it changed the scoring of; returns how many. */
    private int syncChunk(QuizSyncEvent event, Map<String, QuizQuestionView> incomingMap,
                          Map<String, List<QuizSessionQuestion>> rowsBySession, List<String> chunk) {
        List<QuizSessionQuestion> chunkRows = new ArrayList<>();
        Set<String> needRegrade = new LinkedHashSet<>();

        for (String sessionId : chunk) {
            for (QuizSessionQuestion row : rowsBySession.get(sessionId)) {
                chunkRows.add(row);
                QuizQuestionView incoming = incomingMap.get(row.getQuestionId());
                if (incoming == null) continue;

                String newCorrectAnswer = snapshotBuilder.buildCorrectAnswer(incoming);
                String newOptionsSnapshot = snapshotBuilder.buildOptionsSnapshot(incoming, false);

                boolean scoringAffected = false;

                if (!Objects.equals(row.getCorrectAnswer(), newCorrectAnswer)) {
                    row.setCorrectAnswer(newCorrectAnswer);
                    scoringAffected = true;
                }
                if (incoming.scoringMethod() != null
                        && !Objects.equals(row.getScoringMethod(), incoming.scoringMethod())) {
                    row.setScoringMethod(incoming.scoringMethod());
                    scoringAffected = true;
                }

                row.setQuestionText(incoming.questionText());
                row.setOptionsSnapshot(newOptionsSnapshot);

                if (scoringAffected && row.getQuizSessionId() != null) {
                    needRegrade.add(row.getQuizSessionId());
                }
            }
        }

        quizSessionQuestionRepository.saveAll(chunkRows);
        if (needRegrade.isEmpty()) {
            return 0;
        }

        Map<String, QuizSession> affectedSessions = quizSessionRepository.findAllById(List.copyOf(needRegrade)).stream()
                .collect(Collectors.toMap(QuizSession::getId, s -> s, (a, b) -> a));
        Map<String, QuizSessionSubmission> submissionMap = quizSessionSubmissionRepository
                .findAllByQuizSessionIdIn(affectedSessions.keySet())
                .stream()
                .collect(Collectors.toMap(QuizSessionSubmission::getQuizSessionId, s -> s));

        Map<String, List<QuizSessionQuestion>> questionsMap = quizSessionQuestionRepository
                .findAllByQuizSessionIdIn(affectedSessions.keySet())
                .stream()
                .collect(Collectors.groupingBy(QuizSessionQuestion::getQuizSessionId));

        int regradeCount = 0;

        for (QuizSession session : affectedSessions.values()) {
            QuizSessionStatus status = session.getStatus();

            if (status == QuizSessionStatus.IN_PROGRESS) {
                log.debug("Session {} is IN_PROGRESS — snapshot updated, will be graded on submit.", session.getId());
                continue;
            }

            List<QuizSessionQuestion> allSessionQuestions = questionsMap.getOrDefault(session.getId(), Collections.emptyList());

            double totalFraction = 0.0;
            int correctCount = 0;
            for (QuizSessionQuestion q : allSessionQuestions) {
                if (q.isManuallyGraded()) {
                    // PENDING_GRADE: keep existing essay score, non-essay will be re-evaluated
                    totalFraction += q.getScore() != null ? q.getScore() : 0.0;
                    continue;
                }
                IQuestionEvaluator evaluator = questionEvaluatorFactory.resolve(q);
                double fraction = evaluator.evaluate(q);
                q.setScore(fraction);
                if (fraction >= 1.0) correctCount++;
                totalFraction += fraction;
            }
            quizSessionQuestionRepository.saveAll(allSessionQuestions);

            double newRawScore = allSessionQuestions.isEmpty() ? 0.0 : (totalFraction / allSessionQuestions.size()) * 10.0;

            QuizSessionSubmission submission = submissionMap.get(session.getId());

            double oldScore = submission.getScore() != null ? submission.getScore() : 0.0;
            submission.setScore(newRawScore);
            submission.setTotalCorrectAnswers(correctCount);
            quizSessionSubmissionRepository.save(submission);

            // A redelivered chunk regrades to the same score and must not add a history row.
            if (Double.compare(oldScore, newRawScore) != 0) {
                quizScoreHistoryRepository.save(QuizScoreHistory.builder()
                        .quizSessionId(session.getId())
                        .oldScore(oldScore)
                        .newScore(newRawScore)
                        .reason(event.getChangeReason())
                        .gradedAt(LocalDateTime.now())
                        .build());
            }
            regradeCount++;
            log.info("Regraded session {} | old={} new={}", session.getId(), oldScore, newRawScore);
            if (status != QuizSessionStatus.PENDING_GRADE) {
                updateLearningProgress(session.getUserId(), session.getQuizLessonId(), event.getScoringMode());
            }
        }
        return regradeCount;
    }

    private void updateLearningProgress(String userId, String quizLessonId, ScoringMode scoringMode) {
        double effectiveScore = quizScoreAggregator.aggregateScore(userId, quizLessonId, scoringMode);

        QuizProgressSync.record(learningProgressService, dailyGoalService, userId, quizLessonId, effectiveScore);

        log.info("Updated learning progress for userId={} quizLessonId={} effectiveScore={}",
                userId, quizLessonId, effectiveScore);
    }
}
