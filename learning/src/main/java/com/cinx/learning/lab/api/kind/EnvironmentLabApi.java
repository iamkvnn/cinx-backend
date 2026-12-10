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
import com.cinx.common.exception.BadRequestException;
import com.cinx.learning.lab.application.ILabEnvironmentAttemptService;
import com.cinx.learning.lab.application.ILabEnvironmentAuthoringService;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** ENVIRONMENT labs: a machine the learner works in, graded step by step when submitted. */
@Component
@RequiredArgsConstructor
class EnvironmentLabApi implements LabKindApi {
    private final ILabEnvironmentAttemptService environments;
    private final ILabEnvironmentAuthoringService authoring;
    private final LabApiMapper mapper;

    @Override
    public LabKind kind() {
        return LabKind.ENVIRONMENT;
    }

    @Override
    public LabLearnerPayload view(String userId, String lessonId) {
        return mapper.toResponse(environments.view(userId, lessonId));
    }

    @Override
    public void saveWorkspace(String userId, String lessonId, LabWorkspaceRequest request) {
        throw new BadRequestException("An environment lab keeps its work in the machine");
    }

    @Override
    public LabAttemptPayload run(String userId, String lessonId, LabAttemptRequest request) {
        throw new BadRequestException("An environment lab is graded only when submitted");
    }

    @Override
    public LabAttemptPayload submit(String userId, String lessonId, LabAttemptRequest request, String idempotencyKey) {
        return mapper.toResponse(environments.submit(userId, lessonId, request.sessionId(), idempotencyKey));
    }

    @Override
    public LabAttemptPayload attempt(String userId, String attemptId) {
        return mapper.toResponse(environments.attempt(userId, attemptId));
    }

    @Override
    public List<LabAttemptSummaryPayload> attempts(String userId, String lessonId) {
        return environments.attempts(userId, lessonId).stream().<LabAttemptSummaryPayload>map(mapper::toResponse).toList();
    }

    @Override
    public LabAuthoringPayload draft(String userId, String courseId, String lessonId) {
        return mapper.toResponse(authoring.get(userId, courseId, lessonId));
    }

    @Override
    public LabAuthoringPayload create(String userId, String courseId, String lessonId, CreateLabRequest request) {
        return mapper.toResponse(authoring.create(userId, courseId, lessonId, request.imageId()));
    }

    @Override
    public LabAuthoringPayload save(String userId, String courseId, String lessonId, SaveLabDraftRequest request, boolean check,
                                    String draftHash) {
        return mapper.toResponse(authoring.save(userId, courseId, lessonId, mapper.toEnvironmentCommand(request), draftHash));
    }

    @Override
    public LabValidationPayload validation(String userId, String courseId, String lessonId) {
        var check = authoring.validation(userId, courseId, lessonId);
        return check == null ? null : mapper.toResponse(check);
    }

    @Override
    public int itemCount(SaveLabDraftRequest draft) {
        return draft.steps() == null ? 0 : draft.steps().size();
    }
}
