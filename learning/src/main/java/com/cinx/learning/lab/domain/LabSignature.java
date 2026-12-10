package com.cinx.learning.lab.domain;

import java.util.List;

/**
 * The function a FUNCTION-mode lab asks for. Types are the value types of {@code contracts/labs/cinx-lab-runtimes.yaml}.
 */
public record LabSignature(String functionName, List<Param> params, String returnType) {
    public LabSignature {
        params = params == null ? List.of() : List.copyOf(params);
    }

    public record Param(String name, String type) {
    }
}
