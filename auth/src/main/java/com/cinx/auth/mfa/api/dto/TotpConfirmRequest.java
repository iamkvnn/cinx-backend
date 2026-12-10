package com.cinx.auth.mfa.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record TotpConfirmRequest(@NotBlank @Pattern(regexp = "^[0-9]{6}$") String code,
                                 @Size(max = 512) String challengeToken) {
}
