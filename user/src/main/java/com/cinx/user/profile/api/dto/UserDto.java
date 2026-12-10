package com.cinx.user.profile.api.dto;

import com.cinx.user.profile.domain.Gender;
import com.cinx.user.profile.domain.InstructorApplicationStatus;
import com.cinx.user.profile.domain.PartnershipTerminationReasonType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

public record UserDto(
        @Schema(example = "user_123") String userId, 
        @Schema(example = "John Doe") String name, 
        @Schema(example = "johndoe@example.com") String email, 
        @Schema(example = "MALE") Gender gender, 
        @Schema(example = "true") Boolean isReceivePushNotification, 
        @Schema(example = "false") Boolean isInstructorVerified, 
        @Schema(example = "https://example.com/avatar.jpg") String avatarUrl, 
        @Schema(example = "0987654321") String phoneNumber,
        @Schema(example = "Senior Frontend Developer") String bio,
        @Schema(example = "true", description = "Whether a CV is on file; open it through /profiles/me/cv-url") Boolean hasCv,
        @Schema(example = "2025-01-01T10:00:00") LocalDateTime createdAt,
        @Schema(example = "2025-01-01T10:00:00") LocalDateTime updatedAt,
        @Schema(example = "2025-01-01T10:00:00") LocalDateTime lastAccessAt,
        @Schema(example = "2025-01-01T10:00:00") LocalDateTime instructorVerifiedAt,
        @Schema(example = "2025-01-01T10:00:00") LocalDateTime partnershipTerminatedAt,
        @Schema(example = "POLICY_VIOLATION") PartnershipTerminationReasonType partnershipTerminationReasonType,
        @Schema(example = "Repeated policy violations after multiple warnings") String partnershipTerminationReasonDetail,
        @Schema(example = "false") Boolean isPartnershipTerminated,
        @Schema(example = "PENDING") InstructorApplicationStatus instructorApplicationStatus,
        @Schema(example = "true", description = "Whether decorative animations play for this person") Boolean effectsEnabled,
        @Schema(example = "2025-01-01T10:00:00") LocalDateTime instructorApplicationSubmittedAt,
        @Schema(example = "The CV does not show teaching or project experience") String instructorApplicationRejectionReason
) {
}
