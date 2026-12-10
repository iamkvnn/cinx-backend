package com.cinx.user.instructor.api.dto.request;

import jakarta.validation.constraints.Size;

/**
 * References a CV the caller uploaded through the private CV presign, plus the introduction shown on the
 * instructor page. Identity and roles are always derived from the authenticated subject and the review workflow.
 */
public record InstructorApplicationRequest(String cvFileKey, @Size(min = 50, max = 1000) String bio) {
}
