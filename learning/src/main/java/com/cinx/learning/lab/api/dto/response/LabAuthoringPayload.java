package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** The Studio's lab: a CODE draft, a PROJECT draft, or an ENVIRONMENT draft. */
@Schema(oneOf = {LabAuthoringResponse.class, LabProjectAuthoringResponse.class, LabEnvironmentAuthoringResponse.class})
public interface LabAuthoringPayload {
}
