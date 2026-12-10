package com.cinx.learning.lab.domain;

import com.cinx.learning.shared.domain.Model;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/** A numbered snapshot of a lab's draft that attempts run against. The bundle holds the hidden cases: never sent to a learner. */
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class LabRelease extends Model {
    private String lessonId;
    private int number;
    private String contentHash;
    /** JSON snapshot of the lab, its languages, test cases and hints */
    private String bundle;
    private LabReleaseStatus status;
    /** The check of this content; null for a release made before checks existed */
    private LabCheck validation;
    private String createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime publishedAt;
    /** NOT_REQUIRED unless the release is a ROOT lab's: it then waits as PENDING_REVIEW for an admin before it publishes */
    @Builder.Default
    private LabReviewStatus reviewStatus = LabReviewStatus.NOT_REQUIRED;
    /** The admin's reason when the review is REJECTED */
    private String reviewReason;
    private String reviewedBy;
    private LocalDateTime reviewedAt;
    private String reviewSubmittedBy;
    private LocalDateTime reviewSubmittedAt;
}
