package com.cinx.learning.lab.application.query;

import java.util.List;

/** The Studio's PROJECT lab: the draft, its latest check (null before the first) and the published releases, newest first. */
public record LabProjectAuthoringView(LabProjectDraftView draft, LabProjectValidationView validation, List<LabReleaseView> releases) {
}
