package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabSession;

import java.time.LocalDateTime;

/** A machine session (the web's {@code LabSession}); {@code queuePosition} is the 1-based place of a QUEUED one. */
public record LabSessionResponse(
        String id,
        String lessonId,
        LabSession.Status status,
        Integer queuePosition,
        LabSession.Stage stage,
        LocalDateTime startedAt,
        LocalDateTime expiresAt,
        int idleMinutes,
        LocalDateTime endedAt,
        LabSession.EndReason endReason,
        int minutesHeld,
        Integer minutesUsed) {
}
