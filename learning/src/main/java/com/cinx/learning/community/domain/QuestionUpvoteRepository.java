package com.cinx.learning.community.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port: where QuestionUpvote rows are stored. */
public interface QuestionUpvoteRepository {
    Optional<QuestionUpvote> findByQuestionIdAndUserId(String questionId, String userId);

    boolean existsByQuestionIdAndUserId(String questionId, String userId);

    /** Which of these questions the user has upvoted, in one query. */
    List<String> findQuestionIdsByUserIdAndQuestionIdIn(String userId, Collection<String> questionIds);

    void deleteByQuestionId(String questionId);

    void delete(QuestionUpvote entity);

    QuestionUpvote save(QuestionUpvote entity);
}
