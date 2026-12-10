package com.cinx.learning.lab.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.lab.api.dto.response.LabSessionResponse;
import com.cinx.learning.lab.api.dto.response.LabArchiveTicketResponse;
import com.cinx.learning.lab.api.dto.response.LabSessionTicketResponse;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabSessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A learner's machine for an ENVIRONMENT lab: start or queue, poll, end, and the tickets for the terminal socket and the preview.
 * The service checks the lesson's access on start and the owner on every other call; an instructor's test machine is read here too.
 */
@RestController
@RequestMapping("/api/v1/assessments")
@RequiredArgsConstructor
public class LabSessionController {
    private final ILabSessionService sessions;
    private final LabApiMapper mapper;

    @Operation(summary = "Start the learner's machine for the lab, or queue for one; a second call returns the live session", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/labs/{lessonId}/sessions")
    public ResponseEntity<ApiResponse<LabSessionResponse>> start(@PathVariable String lessonId) {
        var session = sessions.start(AuthenticationUtil.extractUserId(), lessonId);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Created", mapper.toResponse(session)));
    }

    @Operation(summary = "A session of the caller; asking keeps a queued one in the queue", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/lab-sessions/{sessionId}")
    public ResponseEntity<ApiResponse<LabSessionResponse>> get(@PathVariable String sessionId) {
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(sessions.get(AuthenticationUtil.extractUserId(), sessionId))));
    }

    @Operation(summary = "End the caller's session and remove the machine", security = @SecurityRequirement(name = "bearer-jwt"))
    @DeleteMapping("/lab-sessions/{sessionId}")
    public ResponseEntity<ApiResponse<LabSessionResponse>> end(@PathVariable String sessionId) {
        return ResponseEntity.ok(ApiResponse.success("Ended", mapper.toResponse(sessions.end(AuthenticationUtil.extractUserId(), sessionId))));
    }

    @Operation(summary = "A one-time ticket (60 s) to download the work dir of a READY session as .tar.gz", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/lab-sessions/{sessionId}/archive-ticket")
    public ResponseEntity<ApiResponse<LabArchiveTicketResponse>> archiveTicket(@PathVariable String sessionId) {
        var view = sessions.archiveTicket(AuthenticationUtil.extractUserId(), sessionId);
        return ResponseEntity.ok(ApiResponse.success("Success", new LabArchiveTicketResponse(view.archiveUrl(), view.expiresAt())));
    }

    @Operation(summary = "A one-time socket ticket (60 s) and the preview URL of a READY session", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/lab-sessions/{sessionId}/ticket")
    public ResponseEntity<ApiResponse<LabSessionTicketResponse>> ticket(@PathVariable String sessionId) {
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(sessions.ticket(AuthenticationUtil.extractUserId(), sessionId))));
    }
}
