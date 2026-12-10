package com.cinx.learning.community.application;

import com.cinx.common.paging.PageResult;

import com.cinx.learning.community.application.command.CreateQnAReportCommand;
import com.cinx.learning.community.application.command.CreateQuestionCommand;
import com.cinx.learning.community.application.command.UpdateQuestionCommand;
import com.cinx.learning.community.application.query.QuestionView;

import java.util.List;

/** The questions of a course's Q&A: asking, reading, searching, voting and reporting. */
public interface ICourseQuestionService {
    QuestionView createQuestion(String userId, CreateQuestionCommand request);
    PageResult<QuestionView> getQuestionsByCourse(String courseId, String lessonId, String currentUserId, int page, int size, String query, String sort, boolean unanswered);
    QuestionView getQuestionById(String questionId, String currentUserId);
    /** Questions already asked in the course that read like this text, so a learner can read before posting. */
    List<QuestionView> findSimilarQuestions(String courseId, String lessonId, String text, String currentUserId);
    QuestionView updateQuestion(String userId, String questionId, UpdateQuestionCommand request);
    void deleteQuestion(String userId, String questionId);
    void deleteQuestionByAdmin(String questionId);
    void upvoteQuestion(String userId, String questionId);
    void reportQuestion(String userId, String questionId, CreateQnAReportCommand request);
}
