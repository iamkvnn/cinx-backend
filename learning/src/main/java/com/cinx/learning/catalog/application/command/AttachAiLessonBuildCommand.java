package com.cinx.learning.catalog.application.command;

/** Make a ready build the lesson's file; {@code targetLessonId} defaults to the lesson the build belongs to. */
public record AttachAiLessonBuildCommand(String targetLessonId, boolean replace) {
}
