package com.cinx.commerce.subscription.api.dto;

import jakarta.validation.constraints.NotBlank;

/** {@code resumeIfCancelling}: the user agreed to keep a plan that was set to end, so the change may un-cancel it first. */
public record SubscriptionChangeRequest(@NotBlank String offerId, Boolean resumeIfCancelling) {
}
