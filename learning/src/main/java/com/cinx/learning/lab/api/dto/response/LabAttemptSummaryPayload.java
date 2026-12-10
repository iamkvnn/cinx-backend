package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** A line of the learner's history on a CODE lab, on a PROJECT lab, or on an ENVIRONMENT lab. */
@Schema(oneOf = {LabAttemptSummaryResponse.class, LabProjectAttemptSummaryResponse.class, LabEnvironmentAttemptSummaryResponse.class})
public interface LabAttemptSummaryPayload {
}
