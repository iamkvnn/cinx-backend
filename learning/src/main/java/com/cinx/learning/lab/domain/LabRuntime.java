package com.cinx.learning.lab.domain;

import java.util.Map;
import java.util.Set;

/**
 * A runtime from {@code contracts/labs/cinx-lab-runtimes.yaml}. {@code types} maps each base value type (and {@code list})
 * to the language's spelling; a runtime without types or stub (SQL) offers PROGRAM mode only.
 */
public record LabRuntime(
        String id,
        String label,
        String language,
        String fileName,
        String programFileName,
        double timeFactor,
        Map<String, String> types,
        Set<String> byReference,
        String stub) {

    public LabRuntime {
        types = types == null ? Map.of() : Map.copyOf(types);
        byReference = byReference == null ? Set.of() : Set.copyOf(byReference);
    }

    public boolean supportsFunctionMode() {
        return !types.isEmpty() && stub != null;
    }

    /** The comment prefix the solution markers are written with */
    public String lineComment() {
        return switch (language) {
            case "python" -> "#";
            case "sql" -> "--";
            default -> "//";
        };
    }
}
