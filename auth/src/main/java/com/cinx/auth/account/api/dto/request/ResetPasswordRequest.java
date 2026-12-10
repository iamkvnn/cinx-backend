package com.cinx.auth.account.api.dto.request;

import com.cinx.auth.shared.domain.Client;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ResetPasswordRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotNull @Pattern(regexp = "^[0-9]{6}$") String code,
        @NotNull @Size(max = 1024) String newPassword,
        @NotNull Client client,
        @Size(max = 120) String deviceName) {
}
