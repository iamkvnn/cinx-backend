package com.cinx.auth.account.api.dto.request;

import com.cinx.auth.shared.domain.Client;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotNull @Size(max = 1024) String password,
        @NotNull Client client,
        @Size(max = 120) String deviceName) {
}
