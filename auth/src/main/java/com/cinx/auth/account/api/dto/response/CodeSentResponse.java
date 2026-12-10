package com.cinx.auth.account.api.dto.response;

public record CodeSentResponse(String email, long expiresInSeconds, long resendAfterSeconds) {
}
