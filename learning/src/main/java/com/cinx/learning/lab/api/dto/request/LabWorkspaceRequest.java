package com.cinx.learning.lab.api.dto.request;

import java.util.Map;

/** CODE saves {@code source} for a runtime; a PROJECT saves {@code files}. */
public record LabWorkspaceRequest(String runtimeId, String source, Map<String, String> files) {
    public LabWorkspaceRequest(String runtimeId, String source) {
        this(runtimeId, source, null);
    }
}
