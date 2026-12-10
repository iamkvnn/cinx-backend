package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.application.command.SaveInstructorVoiceCommand;
import com.cinx.learning.catalog.application.query.InstructorVoiceUploadView;
import com.cinx.learning.catalog.application.query.InstructorVoiceView;

import java.util.Optional;

/** The instructor's own recorded voice (UC-AIC-07). Every method acts on the caller's own voice only. */
public interface IInstructorVoiceService {
    InstructorVoiceView get(String currentUserId);

    InstructorVoiceUploadView createUploadUrl(String currentUserId, String contentType);

    /** Replaces any earlier voice and asks the worker for a preview sentence in it. */
    InstructorVoiceView save(String currentUserId, SaveInstructorVoiceCommand command);

    /** Removes the recording, the preview and the row; a no-op when there is no voice. */
    void delete(String currentUserId);

    /** The caller's recording when the voice is READY: the only key a VIDEO build may carry (BR-AIC-23). */
    Optional<String> readySampleKey(String currentUserId);

    /** The worker's result for a preview build; false when the build is not a voice sample. */
    boolean sampleCompleted(AiBuildCompletedCommand result);

    /** The worker's failure for a preview build; false when the build is not a voice sample. */
    boolean sampleFailed(String buildId, String code, String message);
}
