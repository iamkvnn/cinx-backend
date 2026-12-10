package com.cinx.learning.lab.application.query;

/** A runtime an author can offer; {@code functionMode} false means PROGRAM only (SQL); {@code programFileName} null: same as {@code fileName}. */
public record LabRuntimeView(String id, String label, String language, String fileName, String programFileName, double timeFactor,
                             boolean functionMode) {
}
