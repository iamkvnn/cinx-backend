package com.cinx.learning.catalog.application.command;

import java.util.List;

/** What the render worker reports when a build made its files. */
public record AiBuildCompletedCommand(String buildId, List<File> files, Double durationSeconds, String rendererVersion) {
    public record File(String role, String key, Long bytes) {
    }
}
