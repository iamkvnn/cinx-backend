package com.cinx.learning.lab.api.dto.response;

import java.util.List;

/**
 * {@code GET|POST|PUT …/lab} of an ENVIRONMENT lab (the web's {@code LabEnvironmentAuthoring}). {@code rootAllowed}: the plan grants the
 * ROOT profile; {@code testMachineMinutesLeft}: this month's test-machine minutes, null when unlimited.
 */
public record LabEnvironmentAuthoringResponse(LabEnvironmentDraftResponse draft, LabEnvironmentValidationResponse validation,
                                              List<LabReleaseResponse> releases, LabSessionResponse testSession, boolean rootAllowed,
                                              Long testMachineMinutesLeft) implements LabAuthoringPayload {
}
