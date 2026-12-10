package com.cinx.auth.account.api.dto.request;

import com.cinx.auth.account.domain.EmailCodePurpose;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ResendCodeRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotNull EmailCodePurpose purpose,
        @Size(max = 5) String locale) {
}
