package com.cinx.learning.lab.api.dto.response;

import java.util.List;

/** {@code GET|POST|PUT …/lab}: the draft, its latest check (null before the first) and the published releases, newest first. */
public record LabAuthoringResponse(LabDraftResponse draft, LabCheckResponse validation, List<LabReleaseResponse> releases) implements LabAuthoringPayload {
}
