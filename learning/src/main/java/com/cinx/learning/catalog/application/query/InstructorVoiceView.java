package com.cinx.learning.catalog.application.query;

import java.time.LocalDateTime;

/** What an instructor sees of their own voice; {@code status} is NONE, PROCESSING, READY or FAILED. */
public record InstructorVoiceView(boolean allowed, String status, String consentText, String previewUrl, String error,
                                  LocalDateTime updatedAt) {
}
