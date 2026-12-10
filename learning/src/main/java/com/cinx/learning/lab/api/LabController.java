package com.cinx.learning.lab.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.lab.api.dto.request.LabAttemptRequest;
import com.cinx.learning.lab.api.dto.request.LabWorkspaceRequest;
import com.cinx.learning.lab.api.dto.response.LabAttemptPayload;
import com.cinx.learning.lab.api.dto.response.LabAttemptSummaryPayload;
import com.cinx.learning.lab.api.dto.response.LabLearnerPayload;
import com.cinx.learning.lab.api.dto.response.LabTutorContextResponse;
import com.cinx.learning.lab.api.kind.LabKindApi;
import com.cinx.learning.lab.api.kind.LabKindApis;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabAttemptService;
import com.cinx.learning.lab.application.ILabTutorContextService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * A learner's LAB lesson: the released lab, saved code, runs and submissions. The service checks access to the lesson; the
 * lab's kind picks its {@link LabKindApi}.
 */
@RestController
@RequestMapping("/api/v1/assessments")
@RequiredArgsConstructor
public class LabController {
    private final ILabAttemptService labs;
    private final LabKindApis kinds;
    private final ILabTutorContextService tutor;
    private final LabApiMapper mapper;

    @Operation(summary = "The released lab of a lesson; a PROJECT's body carries kind PROJECT", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/labs/{lessonId}")
    public ResponseEntity<ApiResponse<LabLearnerPayload>> get(@PathVariable String lessonId) {
        String userId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", ofLesson(userId, lessonId).view(userId, lessonId)));
    }

    @Operation(summary = "Save the learner's code for one runtime, or a PROJECT's files", security = @SecurityRequirement(name = "bearer-jwt"))
    @PutMapping("/labs/{lessonId}/workspace")
    public ResponseEntity<ApiResponse<Void>> saveWorkspace(@PathVariable String lessonId, @RequestBody LabWorkspaceRequest request) {
        String userId = AuthenticationUtil.extractUserId();
        ofLesson(userId, lessonId).saveWorkspace(userId, lessonId, request);
        return ResponseEntity.ok(ApiResponse.success("Saved", null));
    }

    @Operation(summary = "Run the code on the visible tests or on custom input; a PROJECT runs its visible tests", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/labs/{lessonId}/runs")
    public ResponseEntity<ApiResponse<LabAttemptPayload>> run(@PathVariable String lessonId, @RequestBody LabAttemptRequest request) {
        String userId = AuthenticationUtil.extractUserId();
        LabAttemptPayload attempt = ofLesson(userId, lessonId).run(userId, lessonId, request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success("Queued", attempt));
    }

    @Operation(summary = "Submit the code for grading on every test", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/labs/{lessonId}/submissions")
    public ResponseEntity<ApiResponse<LabAttemptPayload>> submit(@PathVariable String lessonId,
                                                                 @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                                 @RequestBody LabAttemptRequest request) {
        String userId = AuthenticationUtil.extractUserId();
        LabAttemptPayload attempt = ofLesson(userId, lessonId).submit(userId, lessonId, request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success("Queued", attempt));
    }

    @Operation(summary = "One of the learner's attempts; poll it while QUEUED or RUNNING", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/lab-attempts/{attemptId}")
    public ResponseEntity<ApiResponse<LabAttemptPayload>> attempt(@PathVariable String attemptId) {
        String userId = AuthenticationUtil.extractUserId();
        LabAttemptPayload attempt = kinds.of(labs.kindOfAttempt(userId, attemptId)).attempt(userId, attemptId);
        return ResponseEntity.ok(ApiResponse.success("Success", attempt));
    }

    @Operation(summary = "The learner's runs and submissions on a lab, newest first", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/labs/{lessonId}/attempts")
    public ResponseEntity<ApiResponse<List<LabAttemptSummaryPayload>>> attempts(@PathVariable String lessonId) {
        String userId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", ofLesson(userId, lessonId).attempts(userId, lessonId)));
    }

    @Operation(summary = "What the CozX lab tutor reads about this lab: the statement, the test or task names and the newest graded attempt's failures, as the learner sees them; 403 LAB_TUTOR_DISABLED when the instructor turned CozX off", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/labs/{lessonId}/tutor-context")
    public ResponseEntity<ApiResponse<LabTutorContextResponse>> tutorContext(@PathVariable String lessonId) {
        String userId = AuthenticationUtil.extractUserId();
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(tutor.context(userId, lessonId))));
    }

    /** The lesson's kind decides who answers; the service behind it checks the learner's access. */
    private LabKindApi ofLesson(String userId, String lessonId) {
        return kinds.of(labs.kindOfLesson(userId, lessonId));
    }
}
