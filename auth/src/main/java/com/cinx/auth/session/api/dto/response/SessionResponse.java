package com.cinx.auth.session.api.dto.response;

import java.time.Instant;

public record SessionResponse(String id, String client, String deviceName, Instant createdAt, Instant lastUsedAt,
                              boolean current) {
}
