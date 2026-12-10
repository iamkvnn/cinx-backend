package com.cinx.learning.lab.api.dto.response;

/** A runtime an author can offer; {@code functionMode} false means PROGRAM labs only (SQL). */
public record LabRuntimeResponse(String id, String label, String language, String fileName, String programFileName, double timeFactor,
                                 boolean functionMode) {
}
