package com.cinx.learning.catalog.infrastructure.messaging.event;

/** render.lesson.build.progress v1. */
public record LessonBuildProgressEvent(String buildId, Integer percent, Integer renderedSeconds) {
}
