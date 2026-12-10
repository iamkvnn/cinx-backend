package com.cinx.auth.account.api;

import com.cinx.auth.account.api.dto.request.ChangePasswordRequest;
import com.cinx.auth.account.api.dto.request.EmailOnlyRequest;
import com.cinx.auth.account.api.dto.request.LoginRequest;
import com.cinx.auth.account.api.dto.request.RegisterRequest;
import com.cinx.auth.account.api.dto.request.ResendCodeRequest;
import com.cinx.auth.account.api.dto.request.ResetPasswordRequest;
import com.cinx.auth.account.api.dto.request.VerifyEmailRequest;
import com.cinx.auth.account.api.dto.response.CodeSentResponse;
import com.cinx.auth.account.api.dto.response.SecuritySummaryResponse;
import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.command.LoginCommand;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.ResendCodeCommand;
import com.cinx.auth.account.application.command.ResetPasswordCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.account.application.query.CodeSentView;
import com.cinx.auth.account.application.query.SecuritySummary;
import com.cinx.auth.shared.api.AuthResponses;
import com.cinx.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public sign-in endpoints (cinx-auth.yaml). Bodies are wrapped in {@code ApiResponse}; the contract body is {@code data}. */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AccountController {
    private final AccountService accounts;

    @PostMapping("/register")
    ResponseEntity<ApiResponse<CodeSentResponse>> register(@Valid @RequestBody RegisterRequest request) {
        CodeSentView sent = accounts.register(new RegisterCommand(request.email(), request.password(),
                request.displayName(), request.locale()));
        return ResponseEntity.accepted().body(ApiResponse.success("Verification code sent", toResponse(sent)));
    }

    @PostMapping("/verify-email")
    ApiResponse<Object> verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        return ApiResponse.success("Email verified", AuthResponses.tokens(accounts.verifyEmail(new VerifyEmailCommand(
                request.email(), request.code(), request.client(), request.deviceName()))));
    }

    @PostMapping("/resend-code")
    ResponseEntity<ApiResponse<CodeSentResponse>> resendCode(@Valid @RequestBody ResendCodeRequest request) {
        CodeSentView sent = accounts.resendCode(new ResendCodeCommand(request.email(), request.purpose(), request.locale()));
        return ResponseEntity.accepted().body(ApiResponse.success("Code sent if the account exists", toResponse(sent)));
    }

    @PostMapping("/login")
    ApiResponse<Object> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.success("Signed in", AuthResponses.outcome(accounts.login(new LoginCommand(request.email(),
                request.password(), request.client(), request.deviceName()))));
    }

    @PostMapping("/password/forgot")
    ResponseEntity<ApiResponse<CodeSentResponse>> forgotPassword(@Valid @RequestBody EmailOnlyRequest request) {
        CodeSentView sent = accounts.forgotPassword(request.email(), request.locale());
        return ResponseEntity.accepted().body(ApiResponse.success("If the email has an account, a code was sent", toResponse(sent)));
    }

    @PostMapping("/password/reset")
    ApiResponse<Object> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        return ApiResponse.success("Password changed", AuthResponses.outcome(accounts.resetPassword(
                new ResetPasswordCommand(request.email(), request.code(), request.newPassword(), request.client(),
                        request.deviceName()))));
    }

    @PostMapping("/password/change")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ResponseEntity<Void> changePassword(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ChangePasswordRequest request) {
        accounts.changePassword(jwt.getSubject(), jwt.getClaimAsString("sid"), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me/security")
    @Operation(security = @SecurityRequirement(name = "bearer-jwt"))
    ApiResponse<SecuritySummaryResponse> security(@AuthenticationPrincipal Jwt jwt) {
        SecuritySummary summary = accounts.securitySummary(jwt.getSubject(), jwt.getClaimAsString("sid"));
        return ApiResponse.success("Security fetched", new SecuritySummaryResponse(summary.email(), summary.hasPassword(),
                summary.googleLinked(), summary.totpEnabled(), summary.totpRequired(), summary.recoveryCodesLeft()));
    }

    private static CodeSentResponse toResponse(CodeSentView view) {
        return new CodeSentResponse(view.email(), view.expiresInSeconds(), view.resendAfterSeconds());
    }
}
