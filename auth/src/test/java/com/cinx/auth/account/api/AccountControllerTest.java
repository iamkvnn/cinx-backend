package com.cinx.auth.account.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.api.dto.MfaChallengeResponse;
import com.cinx.auth.shared.api.dto.TokenResponse;
import com.cinx.auth.shared.domain.Client;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

class AccountControllerTest {
    private final AccountService accounts = mock(AccountService.class);
    private final AccountController controller = new AccountController(accounts);
    private final IssuedTokens issued = new IssuedTokens("access", 900, "refresh", 2592000, "s1",
            new IssuedTokens.User("a1", "an@example.com", "An", List.of("LEARNER")));
    private final CodeSentView sent = new CodeSentView("an@example.com", 600, 60);
    private final CodeSentResponse sentResponse = new CodeSentResponse("an@example.com", 600, 60);
    private final Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("a1").claim("sid", "s1").build();

    private static void assertTokens(Object data) {
        assertThat(data).isEqualTo(new TokenResponse("AUTHENTICATED", "access", 900, "refresh", 2592000, "Bearer", "s1",
                new TokenResponse.User("a1", "an@example.com", "An", List.of("LEARNER"))));
    }

    @Test
    void registerIsAcceptedAndReportsWhereTheCodeWent() {
        when(accounts.register(new RegisterCommand("an@example.com", "pw", "An", "vi"))).thenReturn(sent);

        var response = controller.register(new RegisterRequest("an@example.com", "pw", "An", "vi"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().data()).isEqualTo(sentResponse);
    }

    @Test
    void resendAndForgotAreAccepted() {
        EmailCodePurpose purpose = EmailCodePurpose.values()[0];
        when(accounts.resendCode(new ResendCodeCommand("an@example.com", purpose, "en"))).thenReturn(sent);
        when(accounts.forgotPassword("an@example.com", "en")).thenReturn(sent);

        var resend = controller.resendCode(new ResendCodeRequest("an@example.com", purpose, "en"));
        var forgot = controller.forgotPassword(new EmailOnlyRequest("an@example.com", "en"));

        assertThat(resend.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(resend.getBody().data()).isEqualTo(sentResponse);
        assertThat(forgot.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(forgot.getBody().data()).isEqualTo(sentResponse);
    }

    @Test
    void verifyingTheEmailSignsIn() {
        when(accounts.verifyEmail(new VerifyEmailCommand("an@example.com", "123456", Client.WEB, "Chrome")))
                .thenReturn(issued);

        assertTokens(controller.verifyEmail(new VerifyEmailRequest("an@example.com", "123456", Client.WEB, "Chrome"))
                .data());
    }

    @Test
    void loginAnswersWithTokensOrASecondFactorChallenge() {
        when(accounts.login(new LoginCommand("an@example.com", "pw", Client.WEB, null)))
                .thenReturn(new AuthOutcome.Authenticated(issued))
                .thenReturn(new AuthOutcome.Challenged(MfaChallenge.Kind.MFA_REQUIRED, "challenge", 300));
        LoginRequest request = new LoginRequest("an@example.com", "pw", Client.WEB, null);

        assertTokens(controller.login(request).data());
        assertThat(controller.login(request).data())
                .isEqualTo(new MfaChallengeResponse("MFA_REQUIRED", "challenge", 300));
    }

    @Test
    void resettingThePasswordSignsIn() {
        when(accounts.resetPassword(new ResetPasswordCommand("an@example.com", "123456", "new-pw", Client.MOBILE, "Phone")))
                .thenReturn(new AuthOutcome.Authenticated(issued));

        assertTokens(controller.resetPassword(
                new ResetPasswordRequest("an@example.com", "123456", "new-pw", Client.MOBILE, "Phone")).data());
    }

    @Test
    void changingThePasswordActsOnTheCallersAccountAndSession() {
        var response = controller.changePassword(jwt, new ChangePasswordRequest("old", "new"));

        verify(accounts).changePassword("a1", "s1", "old", "new");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void theSecuritySummaryIsTheCallers() {
        when(accounts.securitySummary("a1", "s1"))
                .thenReturn(new SecuritySummary("an@example.com", true, false, true, false, 8));

        assertThat(controller.security(jwt).data())
                .isEqualTo(new SecuritySummaryResponse("an@example.com", true, false, true, false, 8));
    }
}
