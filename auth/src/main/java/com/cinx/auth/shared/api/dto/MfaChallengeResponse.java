package com.cinx.auth.shared.api.dto;

public record MfaChallengeResponse(String status, String challengeToken, long expiresIn) {
}
