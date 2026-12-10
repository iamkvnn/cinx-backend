package com.cinx.learning.community.infrastructure.persistence;

import org.springframework.data.jpa.repository.Query;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.Optional;

@Repository
interface AnswerUpvoteJpaRepository extends JpaRepository<AnswerUpvoteJpaEntity, String> {
    Optional<AnswerUpvoteJpaEntity> findByAnswerIdAndUserId(String answerId, String userId);
    boolean existsByAnswerIdAndUserId(String answerId, String userId);

    @Query("select upvote.answerId from AnswerUpvote upvote where upvote.userId = :userId and upvote.answerId in :answerIds")
    List<String> findAnswerIdsByUserIdAndAnswerIdIn(String userId, Collection<String> answerIds);
    void deleteByAnswerIdIn(Collection<String> answerIds);
}
