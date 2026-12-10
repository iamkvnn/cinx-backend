package com.cinx.auth.mfa.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record MfaLoginRequest(@NotBlank @Size(max = 512) String challengeToken, @NotBlank @Size(max = 32) String code) {
}
