package com.cinx.learning.assessment.application.query;

import java.util.List;

/**
 * One submission as the assistant suggests a grade for it: the assignment, its rubric, the learner's text and
 * readable attachments. The learner is left out on purpose: grade the work, not the person.
 */
public record GradingSnapshot(
        String submissionId,
        String assignmentId,
        String courseId,
        String ownerId,
        String title,
        String description,
        List<Criterion> criteria,
        String content,
        List<Attachment> attachments,
        boolean graded
) {
    public record Criterion(String id, String title, String description, Double maxPoints) {
    }

    /** text is null for a file that is not text or is over the inline limit; a PDF's bytes are read by id. */
    public record Attachment(String id, String fileName, String text) {
    }
}
