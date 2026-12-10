package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** An attempt of a CODE lab, of a PROJECT lab, or of an ENVIRONMENT lab. */
@Schema(oneOf = {LabAttemptResponse.class, LabProjectAttemptResponse.class, LabEnvironmentAttemptResponse.class})
public interface LabAttemptPayload {
}
