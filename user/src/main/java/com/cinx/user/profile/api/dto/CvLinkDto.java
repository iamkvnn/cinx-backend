package com.cinx.user.profile.api.dto;

import com.cinx.user.profile.application.query.CvLink;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** A signed address for a private CV; open it before {@code expiresAt}. */
public record CvLinkDto(
        @Schema(example = "https://bucket.example.com/cvs/user_123/1f2e.pdf?X-Amz-Signature=...") String url,
        @Schema(example = "2025-01-01T10:10:00") LocalDateTime expiresAt
) {
    public static CvLinkDto of(CvLink link) {
        return new CvLinkDto(link.url(), link.expiresAt());
    }
}
