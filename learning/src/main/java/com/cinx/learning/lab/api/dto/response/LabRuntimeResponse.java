package com.cinx.learning.lab.api.dto.response;

import java.util.Map;
import java.util.Set;

/**
 * A runtime an author can offer; {@code functionMode} false means PROGRAM labs only (SQL). {@code stub},
 * {@code types} and {@code byReference} let the editor show a function's starter before the first save.
 */
public record LabRuntimeResponse(String id, String label, String language, String fileName, String programFileName, double timeFactor,
                                 boolean functionMode, Map<String, String> types, Set<String> byReference, String stub) {
}
