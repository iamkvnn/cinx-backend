package com.cinx.learning.community.api.dto.response;

import com.cinx.learning.community.application.query.QuestionSnapshot;

/** GET /internal/qna/questions/{id}: the question a background Q&A draft answers; the asker is left out on purpose. */
public record QuestionSnapshotResponse(
        String questionId,
        String courseId,
        String lessonId,
        String title,
        String content,
        int answersCount,
        boolean instructorAnswered,
        String ownerId
) {
    public static QuestionSnapshotResponse from(QuestionSnapshot view) {
        return new QuestionSnapshotResponse(view.questionId(), view.courseId(), view.lessonId(), view.title(),
                view.content(), view.answersCount(), view.instructorAnswered(), view.ownerId());
    }
}
