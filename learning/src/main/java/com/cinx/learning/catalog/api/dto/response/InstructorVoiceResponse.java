package com.cinx.learning.catalog.api.dto.response;

import java.time.LocalDateTime;

/** status is NONE, PROCESSING, READY or FAILED; previewUrl is set only when READY. */
public record InstructorVoiceResponse(boolean allowed, String status, String consentText, String previewUrl, String error,
                                      LocalDateTime updatedAt) {
}
