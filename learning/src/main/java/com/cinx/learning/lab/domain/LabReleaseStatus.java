package com.cinx.learning.lab.domain;

/** A release is a CANDIDATE while its check runs, then VALIDATED or REJECTED; PUBLISHED is the one learners get, RETIRED the ones it replaced. */
public enum LabReleaseStatus {
    CANDIDATE,
    VALIDATED,
    REJECTED,
    PUBLISHED,
    RETIRED
}
