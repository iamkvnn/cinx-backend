package com.cinx.auth.session.api;

import com.cinx.auth.session.api.dto.RefreshRequest;
import com.cinx.auth.session.api.dto.response.SessionResponse;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.shared.api.AuthResponses;
import com.cinx.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class SessionController {
    private final ISessionService sessions;

    @PostMapping("/refresh")
    ApiResponse<Object> refresh(@Valid @RequestBody RefreshRequest request) {
        return ApiResponse.success("Token refreshed", AuthResponses.tokens(sessions.refresh(request.refreshToken())));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@Valid @RequestBody RefreshRequest request) {
        sessions.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sessions")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ApiResponse<List<SessionResponse>> list(@AuthenticationPrincipal Jwt jwt) {
        String sid = jwt.getClaimAsString("sid");
        sessions.requireActive(jwt.getSubject(), sid);
        return ApiResponse.success("Sessions fetched", sessions.list(jwt.getSubject(), sid).stream()
                .map(view -> new SessionResponse(view.id(), view.client().value(), view.deviceName(), view.createdAt(),
                        view.lastUsedAt(), view.current())).toList());
    }

    @DeleteMapping("/sessions")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ResponseEntity<Void> revokeOthers(@AuthenticationPrincipal Jwt jwt) {
        String sid = jwt.getClaimAsString("sid");
        sessions.requireActive(jwt.getSubject(), sid);
        sessions.revokeOthers(jwt.getSubject(), sid);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/sessions/{sessionId}")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable String sessionId) {
        sessions.requireActive(jwt.getSubject(), jwt.getClaimAsString("sid"));
        sessions.revoke(jwt.getSubject(), sessionId);
        return ResponseEntity.noContent().build();
    }
}
