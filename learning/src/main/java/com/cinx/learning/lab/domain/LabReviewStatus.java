package com.cinx.learning.lab.domain;

/** An admin's review of a release: only a ROOT release is reviewed; it publishes when APPROVED. */
public enum LabReviewStatus {
    NOT_REQUIRED,
    PENDING_REVIEW,
    APPROVED,
    REJECTED
}
