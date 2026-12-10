package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.command.SaveLabEnvironmentCommand;
import com.cinx.learning.lab.application.query.LabEnvironmentAuthoringView;
import com.cinx.learning.lab.application.query.LabEnvironmentCatalogView;
import com.cinx.learning.lab.application.query.LabEnvironmentImageView;
import com.cinx.learning.lab.application.query.LabEnvironmentValidationView;

import java.util.List;

/**
 * An instructor's work on an ENVIRONMENT lab's draft. Every method but {@link #images()} and {@link #catalog()} checks the caller
 * edits the course. A ROOT draft needs the {@code studio.lab.environment.root} feature to be saved, checked or opened as a test machine.
 */
public interface ILabEnvironmentAuthoringService {
    List<LabEnvironmentImageView> images();

    /** The images with what a STANDARD recipe may contain */
    LabEnvironmentCatalogView catalog();

    LabEnvironmentAuthoringView get(String userId, String courseId, String lessonId);

    /** Starts the draft on a base image with the catalog's defaults and no tasks */
    LabEnvironmentAuthoringView create(String userId, String courseId, String lessonId, String imageId);

    /**
     * Replaces the draft and never starts a check; the recipe is held to the catalog (400, the offending field named), a setup script
     * to the ROOT profile (400 LAB_SETUP_NEEDS_ROOT) and ROOT to the plan (403 FEATURE_NOT_ENTITLED). A non-null {@code expectedHash} is the draft hash the author last saw;
     * when the stored one differs the save is refused with EDIT_CONFLICT, and null saves unconditionally.
     */
    LabEnvironmentAuthoringView save(String userId, String courseId, String lessonId, SaveLabEnvironmentCommand command, String expectedHash);

    /**
     * Starts the check of the saved content on a throwaway machine (EDIT_CONFLICT when the draft is no longer {@code contentHash}),
     * or returns the check already passed or running on it. Not metered.
     */
    LabEnvironmentValidationView startCheck(String userId, String courseId, String lessonId, String contentHash);

    /** The latest check of the lesson's draft, whichever content it ran on, or null before the first */
    LabEnvironmentValidationView validation(String userId, String courseId, String lessonId);
}
