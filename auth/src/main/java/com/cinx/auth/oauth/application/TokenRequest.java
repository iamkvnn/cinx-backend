package com.cinx.auth.oauth.application;

public record TokenRequest(String grantType, String clientId, String clientSecret, String audience,
                           String subjectToken, String subjectTokenType, String requestedTokenType) {
}
