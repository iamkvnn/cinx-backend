package com.cinx.learning.lab.api.dto.response;

import java.util.List;

/** {@code GET|POST|PUT …/lab} of a PROJECT lab (the web's {@code LabProjectAuthoring}): the draft, its latest check (null before the first) and the published releases. */
public record LabProjectAuthoringResponse(LabProjectDraftResponse draft, LabProjectValidationResponse validation, List<LabReleaseResponse> releases)
        implements LabAuthoringPayload {
}
