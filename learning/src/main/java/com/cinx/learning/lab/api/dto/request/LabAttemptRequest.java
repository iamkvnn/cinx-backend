package com.cinx.learning.lab.api.dto.request;

import java.util.Map;

/**
 * A run or a submission; {@code customInput} is read for a CODE run only. A PROJECT sends {@code files} (path to content of
 * its editable and own files) instead of {@code runtimeId} and {@code source}. An ENVIRONMENT sends only {@code sessionId}, the
 * live machine to grade.
 */
public record LabAttemptRequest(String runtimeId, String source, String customInput, Map<String, String> files, String sessionId) {
    public LabAttemptRequest(String runtimeId, String source, String customInput, Map<String, String> files) {
        this(runtimeId, source, customInput, files, null);
    }

    public LabAttemptRequest(String runtimeId, String source, String customInput) {
        this(runtimeId, source, customInput, null, null);
    }
}
