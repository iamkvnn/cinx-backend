package com.cinx.learning.catalog.application.event;

/** learning.lesson.build.finished: a build ended, and the author who started it should review it or retry. */
public record LessonBuildFinishedEvent(
        String buildId,
        String courseId,
        String lessonId,
        String lessonTitle,
        String courseTitle,
        String kind,
        String outcome,
        String recipientUserId
) {
    public static final String READY = "READY";
    public static final String FAILED = "FAILED";
}
