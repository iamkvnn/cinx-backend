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
import com.cinx.learning.lab.application.ILabAttemptService;
import com.cinx.learning.lab.application.ILabAuthoringService;
import com.cinx.learning.lab.application.ILabReleaseService;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** CODE labs: one runtime at a time, graded on test cases. */
@Component
@RequiredArgsConstructor
class CodeLabApi implements LabKindApi {
    private final ILabAttemptService labs;
    private final ILabAuthoringService authoring;
    private final ILabReleaseService releases;
    private final LabApiMapper mapper;

    @Override
    public LabKind kind() {
        return LabKind.CODE;
    }

    @Override
    public LabLearnerPayload view(String userId, String lessonId) {
        return mapper.toResponse(labs.view(userId, lessonId));
    }

    @Override
    public void saveWorkspace(String userId, String lessonId, LabWorkspaceRequest request) {
        labs.saveWorkspace(userId, lessonId, request.runtimeId(), request.source());
    }

    @Override
    public LabAttemptPayload run(String userId, String lessonId, LabAttemptRequest request) {
        return mapper.toResponse(labs.run(userId, lessonId, mapper.toCommand(request)));
    }

    @Override
    public LabAttemptPayload submit(String userId, String lessonId, LabAttemptRequest request, String idempotencyKey) {
        return mapper.toResponse(labs.submit(userId, lessonId, mapper.toCommand(request), idempotencyKey));
    }

    @Override
    public LabAttemptPayload attempt(String userId, String attemptId) {
        return mapper.toResponse(labs.attempt(userId, attemptId));
    }

    @Override
    public List<LabAttemptSummaryPayload> attempts(String userId, String lessonId) {
        return labs.attempts(userId, lessonId).stream().<LabAttemptSummaryPayload>map(mapper::toResponse).toList();
    }

    @Override
    public LabAuthoringPayload draft(String userId, String courseId, String lessonId) {
        return mapper.toResponse(authoring.get(userId, courseId, lessonId));
    }

    @Override
    public LabAuthoringPayload create(String userId, String courseId, String lessonId, CreateLabRequest request) {
        return mapper.toResponse(authoring.create(userId, courseId, lessonId, mapper.toCommand(request)));
    }

    @Override
    public LabAuthoringPayload save(String userId, String courseId, String lessonId, SaveLabDraftRequest request, boolean check,
                                    String draftHash) {
        return mapper.toResponse(authoring.save(userId, courseId, lessonId, mapper.toCommand(request), check));
    }

    @Override
    public LabValidationPayload validation(String userId, String courseId, String lessonId) {
        var check = releases.validation(userId, courseId, lessonId);
        return check == null ? null : mapper.toResponse(check);
    }

    @Override
    public int itemCount(SaveLabDraftRequest draft) {
        return draft.cases() == null ? 0 : draft.cases().size();
    }
}
