package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.command.SaveLabProjectCommand;
import com.cinx.learning.lab.application.query.LabProjectAuthoringView;
import com.cinx.learning.lab.application.query.LabProjectValidationView;
import com.cinx.learning.lab.application.query.LabStackView;
import com.cinx.learning.lab.domain.LabKind;

import java.util.List;

/** An instructor's work on a PROJECT lab's draft. Every method but {@link #stacks()} checks the caller edits the course. */
public interface ILabProjectAuthoringService {
    List<LabStackView> stacks();

    /** The kind of the lesson's lab, or null before it has one; it tells the controller whether the CODE or the PROJECT service answers */
    LabKind kindOf(String userId, String courseId, String lessonId);

    LabProjectAuthoringView get(String userId, String courseId, String lessonId);

    /** Starts the draft from the stack's template tree */
    LabProjectAuthoringView create(String userId, String courseId, String lessonId, String stackId);

    /**
     * Replaces the draft; the stack's files are restored and each EDITABLE starter is derived from its markers unless
     * edited. With {@code check}, the check of the saved content starts (or the one already run on it is returned). A
     * non-null {@code expectedHash} is the draft hash the author last saw; when the stored one differs the save is refused
     * with EDIT_CONFLICT, and null saves unconditionally.
     */
    LabProjectAuthoringView save(String userId, String courseId, String lessonId, SaveLabProjectCommand command, boolean check,
                                 String expectedHash);

    /** The latest check of the lesson's draft, or null before the first */
    LabProjectValidationView validation(String userId, String courseId, String lessonId);
}
