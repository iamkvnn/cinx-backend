package com.cinx.auth.oauth.application;

public record TokenGrant(String accessToken, long expiresIn, String issuedTokenType) {
}
