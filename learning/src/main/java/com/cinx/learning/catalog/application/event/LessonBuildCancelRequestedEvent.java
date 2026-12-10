package com.cinx.learning.catalog.application.event;

/** An author cancelled a running build: the render worker stops it and reports what it had rendered. */
public record LessonBuildCancelRequestedEvent(String buildId) {
}
