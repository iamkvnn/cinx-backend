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
import com.cinx.learning.lab.application.ILabProjectAttemptService;
import com.cinx.learning.lab.application.ILabProjectAuthoringService;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** PROJECT labs: a tree of files on a stack, graded by the stack's tests. */
@Component
@RequiredArgsConstructor
class ProjectLabApi implements LabKindApi {
    private final ILabProjectAttemptService projects;
    private final ILabProjectAuthoringService authoring;
    private final LabApiMapper mapper;

    @Override
    public LabKind kind() {
        return LabKind.PROJECT;
    }

    @Override
    public LabLearnerPayload view(String userId, String lessonId) {
        return mapper.toResponse(projects.view(userId, lessonId));
    }

    @Override
    public void saveWorkspace(String userId, String lessonId, LabWorkspaceRequest request) {
        projects.saveWorkspace(userId, lessonId, request.files());
    }

    @Override
    public LabAttemptPayload run(String userId, String lessonId, LabAttemptRequest request) {
        return mapper.toResponse(projects.run(userId, lessonId, request.files()));
    }

    @Override
    public LabAttemptPayload submit(String userId, String lessonId, LabAttemptRequest request, String idempotencyKey) {
        return mapper.toResponse(projects.submit(userId, lessonId, request.files(), idempotencyKey));
    }

    @Override
    public LabAttemptPayload attempt(String userId, String attemptId) {
        return mapper.toResponse(projects.attempt(userId, attemptId));
    }

    @Override
    public List<LabAttemptSummaryPayload> attempts(String userId, String lessonId) {
        return projects.attempts(userId, lessonId).stream().<LabAttemptSummaryPayload>map(mapper::toResponse).toList();
    }

    @Override
    public LabAuthoringPayload draft(String userId, String courseId, String lessonId) {
        return mapper.toResponse(authoring.get(userId, courseId, lessonId));
    }

    @Override
    public LabAuthoringPayload create(String userId, String courseId, String lessonId, CreateLabRequest request) {
        return mapper.toResponse(authoring.create(userId, courseId, lessonId, request.stackId()));
    }

    @Override
    public LabAuthoringPayload save(String userId, String courseId, String lessonId, SaveLabDraftRequest request, boolean check,
                                    String draftHash) {
        return mapper.toResponse(authoring.save(userId, courseId, lessonId, mapper.toProjectCommand(request), check, draftHash));
    }

    @Override
    public LabValidationPayload validation(String userId, String courseId, String lessonId) {
        var check = authoring.validation(userId, courseId, lessonId);
        return check == null ? null : mapper.toResponse(check);
    }

    @Override
    public int itemCount(SaveLabDraftRequest draft) {
        return draft.files() == null ? 0 : draft.files().size();
    }
}
