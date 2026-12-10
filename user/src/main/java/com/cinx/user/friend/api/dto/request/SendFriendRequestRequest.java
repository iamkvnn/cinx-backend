package com.cinx.user.friend.api.dto.request;

import jakarta.validation.constraints.NotBlank;

public record SendFriendRequestRequest(@NotBlank String userId) {
}
