package com.cinx.learning.lab.application.query;

import java.util.List;

/** The Studio's lab: the draft, its latest check (null before the first) and the published releases, newest first. */
public record LabAuthoringView(LabDraftView draft, LabCheckView validation, List<LabReleaseView> releases) {
}
