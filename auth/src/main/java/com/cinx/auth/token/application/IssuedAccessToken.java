package com.cinx.auth.token.application;

import java.time.Instant;

public record IssuedAccessToken(String token, Instant expiresAt, String jti) {
}
