package com.cinx.learning.lab.domain;

import com.cinx.learning.shared.domain.Model;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/** A learner's machine for an ENVIRONMENT lab, or an instructor's test machine; it moves forward only (QUEUED to a terminal status). */
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class LabSession extends Model {
    public enum Purpose {
        LEARN, AUTHOR
    }

    public enum Status {
        QUEUED, STARTING, READY, ENDED, FAILED;

        public boolean terminal() {
            return this == ENDED || this == FAILED;
        }

        public boolean live() {
            return !terminal();
        }
    }

    public enum Stage {
        PULLING, BOOTING, SETUP
    }

    public enum EndReason {
        STOPPED, EXPIRED, IDLE, FAILED, REPLACED
    }

    private String lessonId;
    private String releaseId;
    private String userId;
    private Purpose purpose;
    private Status status;
    private Stage stage;
    private EndReason endReason;
    /** The runner's reason for a FAILED session; for an instructor's eyes only */
    private String detail;
    private int minutesHeld;
    private Integer minutesUsed;
    private int idleMinutes;
    private LocalDateTime createdAt;
    private LocalDateTime queuedAt;
    private LocalDateTime lastSeenAt;
    private LocalDateTime startingAt;
    private LocalDateTime startedAt;
    private LocalDateTime expiresAt;
    private LocalDateTime endedAt;
    /** The smallest "minutes left" warning sent (10, then 2); null before the first */
    private Integer warnedMinutes;

    /** Whether an update moving the session to {@code next} goes forward; a terminal or a still queued session takes none */
    public boolean accepts(Status next) {
        return status != null && status != Status.QUEUED && status.live() && next.ordinal() >= status.ordinal();
    }
}
