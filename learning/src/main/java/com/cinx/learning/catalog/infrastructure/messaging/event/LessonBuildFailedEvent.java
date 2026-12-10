package com.cinx.learning.catalog.infrastructure.messaging.event;

/** render.lesson.build.failed v1; {@code code} CANCELLED is the author's cancellation, with what was rendered. */
public record LessonBuildFailedEvent(String buildId, String code, String message, Integer renderedSeconds) {
}
