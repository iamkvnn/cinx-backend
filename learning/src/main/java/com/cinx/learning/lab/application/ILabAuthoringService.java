package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.command.CreateLabCommand;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.application.query.LabAuthoringView;
import com.cinx.learning.lab.application.query.LabDraftView;
import com.cinx.learning.lab.application.query.LabRuntimeView;

import java.util.List;

/** An instructor's work on a LAB lesson's draft. Every method but {@link #runtimes()} checks the caller edits the course. */
public interface ILabAuthoringService {
    List<LabRuntimeView> runtimes();

    LabAuthoringView get(String userId, String courseId, String lessonId);

    /** Turns CozX on or off for this lab's learners at once, whatever its kind; outside the content hash, so no new check */
    void setTutorEnabled(String userId, String courseId, String lessonId, boolean enabled);

    LabAuthoringView create(String userId, String courseId, String lessonId, CreateLabCommand command);

    /**
     * Replaces the draft; starters are regenerated unless edited, expected outputs kept only where still valid. With
     * {@code check}, the check of the saved content starts (or the one already run on it is returned).
     */
    LabAuthoringView save(String userId, String courseId, String lessonId, SaveLabDraftCommand command, boolean check);
}
