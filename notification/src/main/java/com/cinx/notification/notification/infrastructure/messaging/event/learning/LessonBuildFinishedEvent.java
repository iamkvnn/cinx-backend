package com.cinx.notification.notification.infrastructure.messaging.event.learning;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** learning.lesson.build.finished v1: an AI lesson build ended; the author who started it reviews the result or retries. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LessonBuildFinishedEvent {
    private String buildId;
    private String courseId;
    private String lessonId;
    private String lessonTitle;
    private String courseTitle;
    /** READING_PDF, VIDEO or SLIDES */
    private String kind;
    /** READY or FAILED */
    private String outcome;
    private String recipientUserId;
}
