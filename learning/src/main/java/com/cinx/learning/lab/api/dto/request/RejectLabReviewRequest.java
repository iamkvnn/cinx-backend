package com.cinx.learning.lab.api.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The admin's reason for keeping a ROOT lab release from learners. */
public record RejectLabReviewRequest(@NotBlank @Size(min = 1, max = 1000) String reason) {
}
