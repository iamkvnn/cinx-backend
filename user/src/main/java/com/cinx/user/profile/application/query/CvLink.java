package com.cinx.user.profile.application.query;

import java.time.LocalDateTime;

/** A signed address for a private CV and when it stops working (UTC). */
public record CvLink(String url, LocalDateTime expiresAt) {
}
