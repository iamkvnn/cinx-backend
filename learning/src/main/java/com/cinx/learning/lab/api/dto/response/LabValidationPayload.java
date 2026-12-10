package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** The latest check of a CODE lab, of a PROJECT lab, or of an ENVIRONMENT lab. */
@Schema(oneOf = {LabCheckResponse.class, LabProjectValidationResponse.class, LabEnvironmentValidationResponse.class})
public interface LabValidationPayload {
}
