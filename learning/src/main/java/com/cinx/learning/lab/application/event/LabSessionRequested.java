package com.cinx.learning.lab.application.event;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Payload of {@code LabSessionRequested} v1 (learning to runner). START carries the release, the purpose and the length;
 * STOP only the session id; the fields a STOP does not use are left out.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LabSessionRequested(
        String sessionId,
        String action,
        String lessonId,
        String releaseId,
        String contentHash,
        String purpose,
        Integer minutes,
        Integer idleMinutes,
        Instant requestedAt) {

    public static LabSessionRequested start(String sessionId, String lessonId, String releaseId, String contentHash, String purpose,
                                            int minutes, int idleMinutes, Instant at) {
        return new LabSessionRequested(sessionId, "START", lessonId, releaseId, contentHash, purpose, minutes, idleMinutes, at);
    }

    public static LabSessionRequested stop(String sessionId, Instant at) {
        return new LabSessionRequested(sessionId, "STOP", null, null, null, null, null, null, at);
    }
}
