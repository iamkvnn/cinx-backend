package com.cinx.learning.lab.application.query;

import java.util.List;

/**
 * The Studio's ENVIRONMENT lab: the draft, its latest check (null before the first), the releases (published, retired and those
 * under or past an admin's review) and the open test machine (null when none). {@code rootAllowed}: the instructor's plan grants
 * the ROOT profile; {@code testMachineMinutesLeft}: this month's test-machine minutes, null when unlimited.
 */
public record LabEnvironmentAuthoringView(LabEnvironmentDraftView draft, LabEnvironmentValidationView validation, List<LabReleaseView> releases,
                                          LabSessionView testSession, boolean rootAllowed, Long testMachineMinutesLeft) {
}
