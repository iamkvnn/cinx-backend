package com.cinx.auth.mfa.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CodeRequest(@NotBlank @Size(max = 32) String code) {
}
