package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.api.dto.request.CreateLabRequest;
import com.cinx.learning.lab.api.dto.request.LabAttemptRequest;
import com.cinx.learning.lab.api.dto.request.LabWorkspaceRequest;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabAttemptPayload;
import com.cinx.learning.lab.api.dto.response.LabAttemptSummaryPayload;
import com.cinx.learning.lab.api.dto.response.LabAuthoringPayload;
import com.cinx.learning.lab.api.dto.response.LabLearnerPayload;
import com.cinx.learning.lab.api.dto.response.LabValidationPayload;
import com.cinx.learning.lab.domain.LabKind;

import java.util.List;

/**
 * What the lab endpoints do differently for one {@link LabKind}: which service answers, and how its requests and views
 * are mapped. A new kind is one more implementation; no controller branches on the kind.
 */
public interface LabKindApi {
    LabKind kind();

    // ---- the learner's lab

    LabLearnerPayload view(String userId, String lessonId);

    void saveWorkspace(String userId, String lessonId, LabWorkspaceRequest request);

    LabAttemptPayload run(String userId, String lessonId, LabAttemptRequest request);

    LabAttemptPayload submit(String userId, String lessonId, LabAttemptRequest request, String idempotencyKey);

    LabAttemptPayload attempt(String userId, String attemptId);

    List<LabAttemptSummaryPayload> attempts(String userId, String lessonId);

    // ---- the instructor's draft

    LabAuthoringPayload draft(String userId, String courseId, String lessonId);

    LabAuthoringPayload create(String userId, String courseId, String lessonId, CreateLabRequest request);

    /** {@code draftHash} is the hash the editor last saw (null: none sent); a kind without checks or hashes ignores them. */
    LabAuthoringPayload save(String userId, String courseId, String lessonId, SaveLabDraftRequest request, boolean check,
                             String draftHash);

    /** The latest check of the draft, null before the first. */
    LabValidationPayload validation(String userId, String courseId, String lessonId);

    /** How many gradeable items a draft holds: cases, files or steps. */
    int itemCount(SaveLabDraftRequest draft);
}
