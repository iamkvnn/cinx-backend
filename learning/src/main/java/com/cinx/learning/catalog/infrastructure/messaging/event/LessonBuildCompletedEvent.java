package com.cinx.learning.catalog.infrastructure.messaging.event;

import java.util.List;

/** render.lesson.build.completed v1. */
public record LessonBuildCompletedEvent(String buildId, List<File> files, Double durationSeconds, Integer pages,
                                        String rendererVersion) {
    public record File(String role, String key, String contentType, Long bytes) {
    }
}
