package com.cinx.notification.auth.infrastructure.messaging;

import java.time.Instant;

/** auth `auth.mail.code-requested` v1. The code is plain here and must never be logged. */
public record AuthMailCodeRequestedEvent(
        String eventId,
        String email,
        String displayName,
        Purpose purpose,
        String code,
        String locale,
        Instant expiresAt
) {
    public enum Purpose {VERIFY_EMAIL, RESET_PASSWORD}

    /** Keeps the code out of any accidental log line. */
    @Override
    public String toString() {
        return "AuthMailCodeRequestedEvent[eventId=" + eventId + ", purpose=" + purpose + "]";
    }
}
