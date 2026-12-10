package com.cinx.learning.community.application.query;

/** A learner's question as the assistant drafts an answer to it: no asker identity, the course owner who pays. */
public record QuestionSnapshot(
        String questionId,
        String courseId,
        String lessonId,
        String title,
        String content,
        int answersCount,
        boolean instructorAnswered,
        String ownerId
) {
}
