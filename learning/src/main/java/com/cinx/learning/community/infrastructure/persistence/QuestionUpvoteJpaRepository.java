package com.cinx.learning.community.infrastructure.persistence;

import org.springframework.data.jpa.repository.Query;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
interface QuestionUpvoteJpaRepository extends JpaRepository<QuestionUpvoteJpaEntity, String> {
    Optional<QuestionUpvoteJpaEntity> findByQuestionIdAndUserId(String questionId, String userId);
    boolean existsByQuestionIdAndUserId(String questionId, String userId);

    @Query("select upvote.questionId from QuestionUpvote upvote where upvote.userId = :userId and upvote.questionId in :questionIds")
    List<String> findQuestionIdsByUserIdAndQuestionIdIn(String userId, Collection<String> questionIds);
    void deleteByQuestionId(String questionId);
}
