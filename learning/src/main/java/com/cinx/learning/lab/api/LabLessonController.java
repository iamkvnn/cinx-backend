package com.cinx.learning.lab.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.lab.api.dto.request.CreateLabRequest;
import com.cinx.learning.lab.api.dto.request.LabCheckStartRequest;
import com.cinx.learning.lab.api.dto.request.PublishLabRequest;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabAuthoringPayload;
import com.cinx.learning.lab.api.dto.response.LabValidationPayload;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentCatalogResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentValidationResponse;
import com.cinx.learning.lab.api.dto.response.LabSessionResponse;
import com.cinx.learning.lab.api.dto.response.LabStackResponse;
import com.cinx.learning.lab.api.dto.response.LabReleaseResponse;
import com.cinx.learning.lab.api.dto.response.LabRuntimeResponse;
import com.cinx.learning.lab.api.kind.LabKindApi;
import com.cinx.learning.lab.api.kind.LabKindApis;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabAuthoringService;
import com.cinx.learning.lab.application.ILabEnvironmentAuthoringService;
import com.cinx.learning.lab.application.ILabProjectAuthoringService;
import com.cinx.learning.lab.application.ILabSessionService;
import com.cinx.learning.lab.application.ILabReleaseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Authoring a LAB lesson: the instructor's draft, its checks and releases, guarded like the other lesson content editors. */
@RestController
@RequestMapping("/api/v1/courses")
@RequiredArgsConstructor
public class LabLessonController {
    private static final String CAN_EDIT = "hasAuthority('PERM_learning.curriculum.update.own') or hasAuthority('PERM_learning.course.update.any')";

    private final ILabAuthoringService authoring;
    private final ILabProjectAuthoringService projects;
    private final ILabEnvironmentAuthoringService environments;
    private final ILabSessionService sessions;
    private final ILabReleaseService releases;
    private final LabKindApis kinds;
    private final LabApiMapper mapper;

    @Operation(summary = "The runtimes a lab can offer")
    @GetMapping("/lab-runtimes")
    public ResponseEntity<ApiResponse<List<LabRuntimeResponse>>> runtimes() {
        return ResponseEntity.ok(ApiResponse.success("Success", authoring.runtimes().stream().map(mapper::toResponse).toList()));
    }

    @Operation(summary = "The stacks a PROJECT lab can use, with the tree a new lab starts from")
    @GetMapping("/lab-stacks")
    public ResponseEntity<ApiResponse<List<LabStackResponse>>> stacks() {
        return ResponseEntity.ok(ApiResponse.success("Success", projects.stacks().stream().map(mapper::toResponse).toList()));
    }

    @Operation(summary = "The base machines an ENVIRONMENT lab can start from, with the hosts their proxy allows, and what a STANDARD recipe may contain")
    @GetMapping("/lab-environments")
    public ResponseEntity<ApiResponse<LabEnvironmentCatalogResponse>> environmentCatalog() {
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(environments.catalog())));
    }

    @Operation(summary = "The lab draft of a lesson", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/{courseId}/lessons/{lessonId}/lab")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabAuthoringPayload>> get(@PathVariable String courseId, @PathVariable String lessonId) {
        String userId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", ofLesson(userId, courseId, lessonId).draft(userId, courseId, lessonId)));
    }

    @Operation(summary = "Start the lab draft of a LAB lesson", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{courseId}/lessons/{lessonId}/lab")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabAuthoringPayload>> create(@PathVariable String courseId, @PathVariable String lessonId,
                                                                   @RequestBody(required = false) CreateLabRequest request) {
        String userId = AuthenticationUtil.extractUserId();
        CreateLabRequest asked = request == null ? new CreateLabRequest(null) : request;
        LabAuthoringPayload lab = kinds.of(asked.kind()).create(userId, courseId, lessonId, asked);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Created", lab));
    }

    @Operation(summary = "Save the whole lab draft and, unless check=false, start its check. A PROJECT save may carry If-Match: the draft hash last seen; a stale one answers 409 EDIT_CONFLICT", security = @SecurityRequirement(name = "bearer-jwt"))
    @PutMapping("/{courseId}/lessons/{lessonId}/lab")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabAuthoringPayload>> save(@PathVariable String courseId, @PathVariable String lessonId,
                                                                 @RequestParam(defaultValue = "true") boolean check,
                                                                 @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                                 @RequestBody SaveLabDraftRequest request) {
        String userId = AuthenticationUtil.extractUserId();
        if (request.tutorEnabled() != null) {
            authoring.setTutorEnabled(userId, courseId, lessonId, request.tutorEnabled());
        }
        LabAuthoringPayload lab = kinds.of(request.kind()).save(userId, courseId, lessonId, request, check, draftHash(ifMatch));
        return ResponseEntity.ok(ApiResponse.success("Success", lab));
    }

    @Operation(summary = "The latest check of the lab draft (null before the first)", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/{courseId}/lessons/{lessonId}/lab/validation")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabValidationPayload>> validation(@PathVariable String courseId, @PathVariable String lessonId) {
        String userId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", ofLesson(userId, courseId, lessonId).validation(userId, courseId, lessonId)));
    }

    @Operation(summary = "The lab's published releases, newest first", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/{courseId}/lessons/{lessonId}/lab/releases")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<List<LabReleaseResponse>>> releases(@PathVariable String courseId, @PathVariable String lessonId) {
        var list = releases.releases(AuthenticationUtil.extractUserId(), courseId, lessonId);
        return ResponseEntity.ok(ApiResponse.success("Success", list.stream().map(mapper::toResponse).toList()));
    }

    @Operation(summary = "Publish the content whose check passed", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{courseId}/lessons/{lessonId}/lab/releases")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabReleaseResponse>> publish(@PathVariable String courseId, @PathVariable String lessonId,
                                                                   @RequestBody PublishLabRequest request) {
        var release = releases.publish(AuthenticationUtil.extractUserId(), courseId, lessonId, request.contentHash());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Published", mapper.toResponse(release)));
    }

    @Operation(summary = "Start the check of an ENVIRONMENT draft on a throwaway machine (or return the one already run on this content)", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{courseId}/lessons/{lessonId}/lab/checks")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabEnvironmentValidationResponse>> startCheck(@PathVariable String courseId, @PathVariable String lessonId,
                                                                                  @RequestBody LabCheckStartRequest request) {
        var check = environments.startCheck(AuthenticationUtil.extractUserId(), courseId, lessonId, request.contentHash());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success("Queued", mapper.toResponse(check)));
    }

    @Operation(summary = "Open the instructor's test machine on the current draft of an ENVIRONMENT lab (not metered)", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{courseId}/lessons/{lessonId}/lab/sessions")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabSessionResponse>> openTestMachine(@PathVariable String courseId, @PathVariable String lessonId) {
        var session = sessions.startTestMachine(AuthenticationUtil.extractUserId(), courseId, lessonId);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Created", mapper.toResponse(session)));
    }

    /** The lesson's lab kind decides who answers; a lesson with no lab yet is CODE, whose service answers with its own not-found */
    private LabKindApi ofLesson(String userId, String courseId, String lessonId) {
        return kinds.of(projects.kindOf(userId, courseId, lessonId));
    }

    /** The draft hash of an If-Match header, which may be quoted like an ETag; null when absent */
    private static String draftHash(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            return null;
        }
        String value = ifMatch.strip();
        return value.length() > 1 && value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }
}
