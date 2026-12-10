package com.cinx.learning.catalog.application.command;

/** The uploaded recording's key and how long it ran. */
public record SaveInstructorVoiceCommand(String fileKey, Double durationSeconds) {
}
