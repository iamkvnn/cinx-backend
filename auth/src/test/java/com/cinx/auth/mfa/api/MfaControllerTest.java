package com.cinx.auth.mfa.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.mfa.api.dto.ChallengeRequest;
import com.cinx.auth.mfa.api.dto.CodeRequest;
import com.cinx.auth.mfa.api.dto.MfaLoginRequest;
import com.cinx.auth.mfa.api.dto.TotpConfirmRequest;
import com.cinx.auth.mfa.api.dto.TotpResponses;
import com.cinx.auth.mfa.application.TotpEnrolledView;
import com.cinx.auth.mfa.application.TotpService;
import com.cinx.auth.mfa.application.TotpSetupView;
import com.cinx.auth.session.application.IssuedTokens;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

class MfaControllerTest {
    private final TotpService totp = mock(TotpService.class);
    private final MfaController controller = new MfaController(totp);
    private final Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("a1").claim("sid", "s1").build();
    private final IssuedTokens issued = new IssuedTokens("access", 900, "refresh", 100, "s1",
            new IssuedTokens.User("a1", "an@example.com", "An", List.of()));

    @Test
    void aCodeFinishesTheSecondFactorLogin() {
        when(totp.loginMfa("challenge", "123456")).thenReturn(issued);

        assertThat(controller.loginMfa(new MfaLoginRequest("challenge", "123456")).data().accessToken())
                .isEqualTo("access");
    }

    @Test
    void setupUsesTheBearerTokenWhenThereIsOne() {
        when(totp.setup("a1", "s1", null)).thenReturn(new TotpSetupView("SECRET", "otpauth://x"));

        assertThat(controller.setup(jwt, null).data()).isEqualTo(new TotpResponses.Setup("SECRET", "otpauth://x"));
    }

    @Test
    void setupDuringSignInUsesTheChallengeToken() {
        when(totp.setup(null, null, "challenge")).thenReturn(new TotpSetupView("SECRET", "otpauth://x"));

        assertThat(controller.setup(null, new ChallengeRequest("challenge")).data().secret()).isEqualTo("SECRET");
    }

    @Test
    void confirmingWhileSignedInReturnsOnlyRecoveryCodes() {
        when(totp.confirm("a1", "s1", null, "123456")).thenReturn(new TotpEnrolledView(List.of("r1"), null));

        var data = controller.confirm(jwt, new TotpConfirmRequest("123456", null)).data();

        assertThat(data.recoveryCodes()).containsExactly("r1");
        assertThat(data.tokens()).isNull();
    }

    @Test
    void confirmingDuringSignInAlsoReturnsTokens() {
        when(totp.confirm(null, null, "challenge", "123456")).thenReturn(new TotpEnrolledView(List.of("r1"), issued));

        var data = controller.confirm(null, new TotpConfirmRequest("123456", "challenge")).data();

        assertThat(data.tokens().refreshToken()).isEqualTo("refresh");
    }

    @Test
    void disablingActsOnTheCaller() {
        var response = controller.disable(jwt, new CodeRequest("123456"));

        verify(totp).disable("a1", "s1", "123456");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void stepUpReturnsTheStrongerToken() {
        when(totp.stepUp("a1", "s1", "123456")).thenReturn(issued);

        assertThat(controller.stepUp(jwt, new CodeRequest("123456")).data().sessionId()).isEqualTo("s1");
    }
}
