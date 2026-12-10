package com.cinx.auth.mfa.api.dto;

import com.cinx.auth.shared.api.dto.TokenResponse;

import java.util.List;

public final class TotpResponses {
    private TotpResponses() {
    }

    public record Setup(String secret, String otpauthUri) {
    }

    public record Confirmed(List<String> recoveryCodes, TokenResponse tokens) {
    }
}
