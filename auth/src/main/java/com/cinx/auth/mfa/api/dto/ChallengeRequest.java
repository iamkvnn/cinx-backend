package com.cinx.auth.mfa.api.dto;

import jakarta.validation.constraints.Size;

public record ChallengeRequest(@Size(max = 512) String challengeToken) {
}
