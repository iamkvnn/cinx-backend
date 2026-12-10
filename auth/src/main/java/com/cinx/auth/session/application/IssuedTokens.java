package com.cinx.auth.session.application;

import java.util.List;

/** The result of signing in: an access token, a refresh token, and who the user is. */
public record IssuedTokens(String accessToken, long expiresIn, String refreshToken, long refreshExpiresIn,
                           String sessionId, User user) {
    public record User(String id, String email, String name, List<String> roles) {
    }
}
