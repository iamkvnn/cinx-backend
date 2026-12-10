package com.cinx.auth.session.application;

import com.cinx.auth.shared.domain.Client;

import java.time.Instant;

public record SessionView(String id, Client client, String deviceName, Instant createdAt, Instant lastUsedAt,
                          boolean current) {
}
