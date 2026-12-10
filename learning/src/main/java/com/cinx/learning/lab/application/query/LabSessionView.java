package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabSession;

import java.time.LocalDateTime;

/** A machine session as its owner reads it (the web's {@code LabSession}); {@code detail} is never part of it. */
public record LabSessionView(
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
