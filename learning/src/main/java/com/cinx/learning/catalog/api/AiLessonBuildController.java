package com.cinx.learning.catalog.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.catalog.api.dto.request.AttachAiLessonBuildRequest;
import com.cinx.learning.catalog.api.dto.request.StartAiLessonBuildRequest;
import com.cinx.learning.catalog.api.dto.response.AiLessonBuildResponse;
import com.cinx.learning.catalog.api.dto.response.AiLessonBuildsResponse;
import com.cinx.learning.catalog.api.mapper.AiLessonBuildApiMapper;
import com.cinx.learning.catalog.application.IAiLessonBuildService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exports of an AI lesson draft (reading PDF, slides, video). Editors of the course only; the service checks that. */
@RestController
@RequestMapping("/api/v1/courses/{courseId}/lessons/{lessonId}/ai-builds")
@RequiredArgsConstructor
public class AiLessonBuildController {
    private static final String CURRICULUM_EDITOR =
            "hasAuthority('PERM_learning.curriculum.update.own') or hasAuthority('PERM_learning.course.update.any')";

    private final IAiLessonBuildService buildService;
    private final AiLessonBuildApiMapper mapper;

    @GetMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<AiLessonBuildsResponse>> list(@PathVariable String courseId, @PathVariable String lessonId) {
        String currentUserId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(buildService.list(currentUserId, courseId, lessonId))));
    }

    @PostMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<AiLessonBuildResponse>> start(
            @PathVariable String courseId,
            @PathVariable String lessonId,
            @Valid @RequestBody StartAiLessonBuildRequest request
    ) {
        String currentUserId = AuthenticationUtil.extractUserId();
        AiLessonBuildResponse build = mapper.toResponse(buildService.start(currentUserId, courseId, lessonId, mapper.toCommand(request)));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success("Accepted", build));
    }

    @PostMapping("/{buildId}/cancel")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<AiLessonBuildResponse>> cancel(
            @PathVariable String courseId,
            @PathVariable String lessonId,
            @PathVariable String buildId
    ) {
        String currentUserId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(buildService.cancel(currentUserId, courseId, lessonId, buildId))));
    }

    @PostMapping("/{buildId}/attach")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<AiLessonBuildResponse>> attach(
            @PathVariable String courseId,
            @PathVariable String lessonId,
            @PathVariable String buildId,
            @RequestBody(required = false) @Valid AttachAiLessonBuildRequest request
    ) {
        String currentUserId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(buildService.attach(currentUserId, courseId, lessonId, buildId, mapper.toCommand(request)))));
    }
}
