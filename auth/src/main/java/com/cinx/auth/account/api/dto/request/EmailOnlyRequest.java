package com.cinx.auth.account.api.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record EmailOnlyRequest(@NotBlank @Email @Size(max = 254) String email, @Size(max = 5) String locale) {
}
