package com.cinx.auth.shared.api.dto;

import java.util.List;

public record TokenResponse(String status, String accessToken, long expiresIn, String refreshToken,
                            long refreshExpiresIn, String tokenType, String sessionId, User user) {
    public record User(String id, String email, String name, List<String> roles) {
    }
}
