package com.cinx.learning.lab.application;

import com.cinx.common.paging.PageResult;
import com.cinx.learning.lab.application.query.LabReviewView;
import com.cinx.learning.lab.domain.LabReviewStatus;

/** An admin's review of the ROOT lab releases: scripts that run as root wait here before learners get them. Callers are admins. */
public interface ILabReviewService {
    /** Releases in one review status: the oldest submission first while PENDING_REVIEW, the newest first otherwise */
    PageResult<LabReviewView> list(LabReviewStatus status, int page, int size);

    /** One release with its scripts, recipe and tasks (the detail part of the view is set) */
    LabReviewView get(String releaseId);

    /** Publishes the release, retiring the one learners had; 409 LAB_REVIEW_NOT_PENDING unless it is PENDING_REVIEW */
    LabReviewView approve(String adminId, String releaseId);

    /** Keeps the release from learners and stores the reason (1 to 1000 characters); 409 LAB_REVIEW_NOT_PENDING unless PENDING_REVIEW */
    LabReviewView reject(String adminId, String releaseId, String reason);
}
