package com.cinx.learning.catalog.application.event;

/** learning.lesson.deleted: a lesson left a course; {@code lessonId} is the stable id. */
public record LessonDeletedEvent(String courseId, String lessonId, String lessonType) {
}
