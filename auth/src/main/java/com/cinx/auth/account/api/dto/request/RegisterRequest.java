package com.cinx.auth.account.api.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Email @Size(max = 254) String email,
        // the length rule is the password policy's, so a short password answers WEAK_PASSWORD, not a field error
        @NotNull @Size(max = 1024) String password,
        @NotBlank @Size(max = 80) String displayName,
        @Size(max = 5) String locale) {
}
