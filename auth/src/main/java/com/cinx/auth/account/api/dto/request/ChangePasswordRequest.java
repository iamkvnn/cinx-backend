package com.cinx.auth.account.api.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ChangePasswordRequest(@NotNull @Size(max = 1024) String currentPassword,
                                    @NotNull @Size(max = 1024) String newPassword) {
}
