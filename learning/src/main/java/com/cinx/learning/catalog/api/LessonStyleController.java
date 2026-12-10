package com.cinx.learning.catalog.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.catalog.api.dto.request.CheckLessonStyleRequest;
import com.cinx.learning.catalog.api.dto.request.SaveLessonStyleRequest;
import com.cinx.learning.catalog.api.dto.response.CourseLessonStyleResponse;
import com.cinx.learning.catalog.api.mapper.LessonStyleApiMapper;
import com.cinx.learning.catalog.application.ICourseLessonStyleService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The lesson style of a course and the stateless style check (UC-AIS-03, 04). The course team's roles are checked in the service. */
@RestController
@RequestMapping("/api/v1/learning/instructor")
@RequiredArgsConstructor
public class LessonStyleController {
    private static final String CURRICULUM_EDITOR =
            "hasAuthority('PERM_learning.curriculum.update.own') or hasAuthority('PERM_learning.course.update.any')";

    private final ICourseLessonStyleService lessonStyleService;
    private final LessonStyleApiMapper mapper;

    @GetMapping("/courses/{courseId}/lesson-style")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<CourseLessonStyleResponse>> get(@PathVariable String courseId) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(lessonStyleService.get(AuthenticationUtil.extractUserId(), courseId))));
    }

    @PutMapping("/courses/{courseId}/lesson-style")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<CourseLessonStyleResponse>> save(@PathVariable String courseId,
                                                                       @Valid @RequestBody SaveLessonStyleRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(lessonStyleService.save(AuthenticationUtil.extractUserId(), courseId, mapper.toCommand(request)))));
    }

    @PostMapping("/lesson-styles/check")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<JsonNode>> check(@Valid @RequestBody CheckLessonStyleRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success", lessonStyleService.check(request.spec())));
    }
}
