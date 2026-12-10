package com.cinx.learning.lab.application.event;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * Payload of {@code LabRunRequested} v1 (learning → runner); the runner fetches the bundle by release id and hash. A PROJECT
 * attempt sets {@code kind} and {@code files} and leaves {@code source} empty; both are left out of a CODE payload. An
 * ENVIRONMENT attempt sets {@code kind} and, for a learner's submit, {@code sessionId}.
 */
public record LabRunRequested(
        String attemptId,
        String lessonId,
        String releaseId,
        String contentHash,
        String purpose,
        String runtimeId,
        String source,
        String customInput,
        List<String> caseIds,
        Limits limits,
        @JsonInclude(JsonInclude.Include.NON_NULL) String kind,
        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> files,
        @JsonInclude(JsonInclude.Include.NON_NULL) String sessionId) {

    public LabRunRequested(String attemptId, String lessonId, String releaseId, String contentHash, String purpose, String runtimeId,
                           String source, String customInput, List<String> caseIds, Limits limits, String kind, Map<String, String> files) {
        this(attemptId, lessonId, releaseId, contentHash, purpose, runtimeId, source, customInput, caseIds, limits, kind, files, null);
    }

    public LabRunRequested(String attemptId, String lessonId, String releaseId, String contentHash, String purpose, String runtimeId,
                           String source, String customInput, List<String> caseIds, Limits limits) {
        this(attemptId, lessonId, releaseId, contentHash, purpose, runtimeId, source, customInput, caseIds, limits, null, null, null);
    }

    @JsonIgnore
    public boolean isEnvironment() {
        return "ENVIRONMENT".equals(kind);
    }

    @JsonIgnore
    public boolean isProject() {
        return "PROJECT".equals(kind);
    }

    /** {@code timeLimitMs} is already multiplied by the runtime's time factor; for a PROJECT it is the whole run */
    public record Limits(int timeLimitMs, int memoryLimitMb, int outputLimitBytes) {
    }
}
