package com.cinx.auth.account.application.query;

public record CodeSentView(String email, long expiresInSeconds, long resendAfterSeconds) {
}
