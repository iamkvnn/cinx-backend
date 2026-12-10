package com.cinx.learning.assessment.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageQuery;
import com.cinx.learning.assessment.application.command.GradeEssayCommand;
import com.cinx.learning.assessment.application.mapper.QuizSessionMapper;
import com.cinx.learning.assessment.application.query.QuizQuestionAnalyticsView;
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
import com.cinx.learning.shared.domain.QuizSessionStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class QuizGradingService implements IQuizGradingService {
    private final QuizScoreAggregator quizScoreAggregator;
    private final QuizSessionRepository quizSessionRepository;
    private final CourseService courseService;
    private final QuizSessionMapper quizSessionMapper;
    private final QuizSessionSubmissionRepository quizSessionSubmissionRepository;
    private final QuizSessionQuestionRepository quizSessionQuestionRepository;
    private final ILearningProgressService learningProgressService;
    private final IDailyGoalService dailyGoalService;

    @Override
    @Transactional
    public QuizSessionView gradeEssay(String sessionId, GradeEssayCommand request) {
        QuizSession session = quizSessionRepository.findById(sessionId)
                .orElseThrow(() -> new NotFoundException("Quiz session not found"));

        if (session.getStatus() != QuizSessionStatus.PENDING_GRADE) {
            throw new BadRequestException(ErrorCode.QUIZ_SESSION_NOT_PENDING_GRADING, "Quiz session is not pending essay grading");
        }

        Map<String, Double> scoreMap = buildEssayScoreMap(request);

        List<QuizSessionQuestion> questions = quizSessionQuestionRepository.findAllEssayByQuizSessionId(sessionId);
        questions.stream()
                .filter(QuizSessionQuestion::isManuallyGraded)
                .forEach(q -> {
                    Double assignedScore = scoreMap.get(q.getQuestionId());
                    if (assignedScore == null) {
                        throw new BadRequestException(ErrorCode.QUIZ_ESSAY_SCORE_INVALID, "Missing score for essay question: " + q.getQuestionId());
                    }
                    q.setScore(assignedScore / 10.0);
                });

        quizSessionQuestionRepository.saveAll(questions);

        List<QuizSessionQuestion> allQuestions = quizSessionQuestionRepository
                .findAllByQuizSessionId(sessionId, PageQuery.unpaged())
                .content();

        double totalFraction = allQuestions.stream()
                .mapToDouble(q -> q.getScore() != null ? q.getScore() : 0.0)
                .sum();
        double rawScore = allQuestions.isEmpty() ? 0.0 : (totalFraction / allQuestions.size()) * 10.0;
        int correctCount = (int) allQuestions.stream()
                .filter(q -> q.getScore() != null && q.getScore() >= 1.0)
                .count();

        session.setStatus(QuizSessionStatus.GRADED);
        quizSessionRepository.save(session);

        QuizSessionSubmission submission = quizSessionSubmissionRepository
                .findByQuizSessionId(sessionId)
                .orElseThrow(() -> new BadRequestException("Quiz session submission not found"));
        submission.setScore(rawScore);
        submission.setTotalCorrectAnswers(correctCount);
        quizSessionSubmissionRepository.save(submission);

        double effectiveScore = quizScoreAggregator.aggregateScore(session.getCourseId(), session.getUserId(), session.getQuizLessonId());
        log.info("Essay graded for session {}. rawScore={} effectiveScore={}", sessionId, rawScore, effectiveScore);

        QuizProgressSync.record(learningProgressService, dailyGoalService, session.getUserId(), session.getQuizLessonId(),
                effectiveScore);

        return toView(session);
    }

    @Override
    public List<QuizQuestionAnalyticsView> getQuizAnalytics(String courseId, String lessonId) {
        courseService.getQuizLessonById(courseId, lessonId);
        return quizSessionQuestionRepository.getQuizAnalyticsByQuizId(lessonId)
                .stream()
                .map(obj -> new QuizQuestionAnalyticsView(
                        (String) obj[0],
                        ((Number) obj[1]).intValue(),
                        ((Number) obj[2]).intValue(),
                        ((Number) obj[1]).doubleValue() == 0 ? 0.0 : ((Number) obj[2]).doubleValue() / ((Number) obj[1]).doubleValue()
                ))
                .collect(Collectors.toList());
    }


    private Map<String, Double> buildEssayScoreMap(GradeEssayCommand request) {
        if (request == null || request.scores() == null || request.scores().isEmpty()) {
            throw new BadRequestException(ErrorCode.QUIZ_ESSAY_SCORE_INVALID, "Essay scores are required");
        }
        Map<String, Double> scoreMap = new HashMap<>();
        for (GradeEssayCommand.EssayQuestionScore score : request.scores()) {
            if (score == null) {
                throw new BadRequestException(ErrorCode.QUIZ_ESSAY_SCORE_INVALID, "Essay scores must not contain null items");
            }
            if (scoreMap.putIfAbsent(score.questionId(), score.score()) != null) {
                throw new BadRequestException(ErrorCode.QUIZ_ESSAY_SCORE_INVALID, "Duplicate score for essay question: " + score.questionId());
            }
        }
        return scoreMap;
    }

    private QuizSessionView toView(QuizSession session) {
        return quizSessionMapper.toDto(session, quizSessionSubmissionRepository.findByQuizSessionId(session.getId()).orElse(null));
    }
}
