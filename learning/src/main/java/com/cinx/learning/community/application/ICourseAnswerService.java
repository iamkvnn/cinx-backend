package com.cinx.learning.community.application;

import com.cinx.common.paging.PageResult;

import com.cinx.learning.community.application.command.CreateAnswerCommand;
import com.cinx.learning.community.application.command.CreateQnAReportCommand;
import com.cinx.learning.community.application.command.UpdateAnswerCommand;
import com.cinx.learning.community.application.query.AnswerView;
import com.cinx.learning.community.domain.CourseQuestion;

import java.util.List;

/** The answers and replies of a course's Q&A: posting, reading, voting, marking helpful and reporting. */
public interface ICourseAnswerService {
    AnswerView createAnswer(String userId, String questionId, CreateAnswerCommand request);

    /**
     * One answer with the same content under each question, in the order given. The participation and instructor
     * checks run once per course, not once per question.
     */
    List<AnswerView> createAnswers(String userId, List<CourseQuestion> questions, String content, Boolean aiAssisted);

    PageResult<AnswerView> getAnswersForQuestion(String questionId, String currentUserId, int page, int size, String sort);
    PageResult<AnswerView> getReplies(String parentAnswerId, String currentUserId, int page, int size, String sort);
    AnswerView updateAnswer(String userId, String answerId, UpdateAnswerCommand request);
    void deleteAnswer(String userId, String answerId);
    void deleteAnswerByAdmin(String answerId);
    void upvoteAnswer(String userId, String answerId);
    void markAnswerHelpful(String userId, String answerId);
    void unmarkAnswerHelpful(String userId, String answerId);
    void reportAnswer(String userId, String answerId, CreateQnAReportCommand request);
}
