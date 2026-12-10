package com.cinx.learning.community.application;

import com.cinx.learning.community.application.mapper.CourseQnAMapper;
import com.cinx.learning.community.application.query.AnswerView;
import com.cinx.learning.community.application.query.QuestionView;
import com.cinx.learning.community.application.query.UserSummaryView;
import com.cinx.learning.community.domain.AnswerHelpfulMarkRepository;
import com.cinx.learning.community.domain.AnswerUpvoteRepository;
import com.cinx.learning.community.domain.CourseAnswer;
import com.cinx.learning.community.domain.CourseAnswerRepository;
import com.cinx.learning.community.domain.CourseQuestion;
import com.cinx.learning.community.domain.QuestionUpvoteRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the question and answer views both Q&A services return: the viewer's flags and the counts of a whole list come
 * from a few queries, and the authors from one best-effort user read.
 */
@Component
@RequiredArgsConstructor
class QnAViews {
    private final QuestionUpvoteRepository questionUpvoteRepository;
    private final AnswerUpvoteRepository answerUpvoteRepository;
    private final CourseAnswerRepository answerRepository;
    private final AnswerHelpfulMarkRepository answerHelpfulMarkRepository;
    private final CourseQnAMapper mapper;
    private final UserSummaryDirectory userClient;

    /** The views by question id; the upvote flags and answer counts of the whole list come from two queries. */
    Map<String, QuestionView> questionViews(List<CourseQuestion> questions, String currentUserId) {
        List<String> ids = questions.stream().map(CourseQuestion::getId).toList();
        Set<String> upvoted = currentUserId == null ? Set.of()
                : new HashSet<>(questionUpvoteRepository.findQuestionIdsByUserIdAndQuestionIdIn(currentUserId, ids));
        Map<String, Integer> answers = answerRepository.countByQuestionIdIn(ids);
        Map<String, QuestionView> views = new HashMap<>();
        for (CourseQuestion question : questions) {
            QuestionView dto = mapper.toDto(question);
            if (currentUserId != null) {
                dto.setHasUpvoted(upvoted.contains(question.getId()));
            }
            dto.setAnswersCount(answers.getOrDefault(question.getId(), 0));
            views.put(question.getId(), dto);
        }
        return views;
    }

    /** One question, with its author. */
    QuestionView questionView(CourseQuestion question, String currentUserId) {
        QuestionView dto = questionViews(List.of(question), currentUserId).get(question.getId());
        attachQuestionAuthors(List.of(dto));
        return dto;
    }

    /** The views by answer id; the upvote flags, helpful marks and reply counts of the whole list come from three queries. */
    Map<String, AnswerView> answerViews(List<CourseAnswer> answers, String currentUserId) {
        Set<String> markedAnswerIds = markedAnswerIds(currentUserId, answers);
        List<String> ids = answers.stream().map(CourseAnswer::getId).toList();
        Set<String> upvoted = currentUserId == null ? Set.of()
                : new HashSet<>(answerUpvoteRepository.findAnswerIdsByUserIdAndAnswerIdIn(currentUserId, ids));
        Map<String, Integer> replies = answerRepository.countByParentAnswerIdIn(ids);
        Map<String, AnswerView> views = new HashMap<>();
        for (CourseAnswer answer : answers) {
            AnswerView dto = mapper.toDto(answer);
            dto.setMarkedHelpfulByCurrentUser(markedAnswerIds.contains(answer.getId()));
            if (currentUserId != null) {
                dto.setHasUpvoted(upvoted.contains(answer.getId()));
            }
            dto.setRepliesCount(replies.getOrDefault(answer.getId(), 0));
            views.put(answer.getId(), dto);
        }
        return views;
    }

    /** One answer, with its author. */
    AnswerView answerView(CourseAnswer answer, String currentUserId) {
        AnswerView dto = answerViews(List.of(answer), currentUserId).get(answer.getId());
        attachAnswerAuthors(List.of(dto));
        return dto;
    }

    void attachQuestionAuthors(List<QuestionView> questions) {
        Map<String, UserSummaryView> usersById = fetchUsersById(questions.stream().map(QuestionView::getUserId).toList());
        questions.forEach(q -> q.setUser(usersById.get(q.getUserId())));
    }

    void attachAnswerAuthors(List<AnswerView> answers) {
        Map<String, UserSummaryView> usersById = fetchUsersById(answers.stream().map(AnswerView::getUserId).toList());
        answers.forEach(a -> a.setUser(usersById.get(a.getUserId())));
    }

    private Map<String, UserSummaryView> fetchUsersById(Collection<String> ids) {
        return UserSummaryDirectory.bestEffort(userClient, ids, "Q&A author");
    }

    private Set<String> markedAnswerIds(String currentUserId, List<CourseAnswer> answers) {
        if (currentUserId == null || answers.isEmpty()) {
            return Set.of();
        }
        List<String> answerIds = answers.stream().map(CourseAnswer::getId).toList();
        return new HashSet<>(answerHelpfulMarkRepository.findAnswerIdsByUserIdAndAnswerIdIn(currentUserId, answerIds));
    }
}
