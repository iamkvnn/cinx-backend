package com.cinx.learning.assessment.application;

import com.cinx.learning.assessment.application.command.GradeEssayCommand;
import com.cinx.learning.assessment.application.query.QuizQuestionAnalyticsView;
import com.cinx.learning.assessment.application.query.QuizSessionView;

import java.util.List;

/** The instructor's side of a quiz: marking essay answers by hand, and per-question statistics. */
public interface IQuizGradingService {
    QuizSessionView gradeEssay(String sessionId, GradeEssayCommand request);

    List<QuizQuestionAnalyticsView> getQuizAnalytics(String courseId, String lessonId);
}
