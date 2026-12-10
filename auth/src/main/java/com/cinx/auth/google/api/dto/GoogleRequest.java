package com.cinx.auth.google.api.dto;

import com.cinx.auth.shared.domain.Client;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record GoogleRequest(@NotBlank @Size(max = 8192) String idToken, @NotNull Client client,
                            @Size(max = 120) String deviceName, @Size(max = 5) String locale) {
}
