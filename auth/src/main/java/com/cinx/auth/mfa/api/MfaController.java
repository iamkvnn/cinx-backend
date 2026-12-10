package com.cinx.auth.mfa.api;

import com.cinx.auth.mfa.api.dto.ChallengeRequest;
import com.cinx.auth.mfa.api.dto.CodeRequest;
import com.cinx.auth.mfa.api.dto.MfaLoginRequest;
import com.cinx.auth.mfa.api.dto.TotpConfirmRequest;
import com.cinx.auth.mfa.api.dto.TotpResponses;
import com.cinx.auth.mfa.application.TotpEnrolledView;
import com.cinx.auth.mfa.application.TotpService;
import com.cinx.auth.mfa.application.TotpSetupView;
import com.cinx.auth.shared.api.AuthResponses;
import com.cinx.auth.shared.api.dto.TokenResponse;
import com.cinx.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** TOTP endpoints. setup and confirm are public: they take a bearer token or a MFA_SETUP_REQUIRED challenge. */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class MfaController {
    private final TotpService totp;

    @PostMapping("/login/mfa")
    ApiResponse<TokenResponse> loginMfa(@Valid @RequestBody MfaLoginRequest request) {
        return ApiResponse.success("Signed in", AuthResponses.tokens(totp.loginMfa(request.challengeToken(), request.code())));
    }

    @PostMapping("/mfa/totp/setup")
    ApiResponse<TotpResponses.Setup> setup(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody(required = false) ChallengeRequest request) {
        TotpSetupView view = totp.setup(jwt == null ? null : jwt.getSubject(), jwt == null ? null : jwt.getClaimAsString("sid"), request == null ? null : request.challengeToken());
        return ApiResponse.success("Scan the code with an authenticator app", new TotpResponses.Setup(view.secret(), view.otpauthUri()));
    }

    @PostMapping("/mfa/totp/confirm")
    ApiResponse<TotpResponses.Confirmed> confirm(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TotpConfirmRequest request) {
        TotpEnrolledView view = totp.confirm(jwt == null ? null : jwt.getSubject(),
                jwt == null ? null : jwt.getClaimAsString("sid"), request.challengeToken(), request.code());
        return ApiResponse.success("Two-step verification is on", new TotpResponses.Confirmed(view.recoveryCodes(),
                view.tokens() == null ? null : AuthResponses.tokens(view.tokens())));
    }

    @DeleteMapping("/mfa/totp")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ResponseEntity<Void> disable(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CodeRequest request) {
        totp.disable(jwt.getSubject(), jwt.getClaimAsString("sid"), request.code());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/step-up")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ApiResponse<TokenResponse> stepUp(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CodeRequest request) {
        return ApiResponse.success("Verified", AuthResponses.tokens(totp.stepUp(jwt.getSubject(), jwt.getClaimAsString("sid"),
                request.code())));
    }
}
