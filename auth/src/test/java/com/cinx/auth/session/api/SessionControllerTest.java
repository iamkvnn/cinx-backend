package com.cinx.auth.session.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.session.api.dto.RefreshRequest;
import com.cinx.auth.session.api.dto.response.SessionResponse;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.session.application.SessionView;
import com.cinx.auth.shared.api.dto.TokenResponse;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

class SessionControllerTest {
    private final ISessionService sessions = mock(ISessionService.class);
    private final SessionController controller = new SessionController(sessions);
    private final Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("a1").claim("sid", "s1").build();

    @Test
    void refreshReturnsTheRotatedTokens() {
        when(sessions.refresh("old")).thenReturn(new IssuedTokens("access", 900, "next", 100, "s1",
                new IssuedTokens.User("a1", "an@example.com", "An", List.of())));

        TokenResponse data = (TokenResponse) controller.refresh(new RefreshRequest("old")).data();

        assertThat(data.refreshToken()).isEqualTo("next");
        assertThat(data.sessionId()).isEqualTo("s1");
    }

    @Test
    void logoutRevokesTheSessionBehindTheToken() {
        var response = controller.logout(new RefreshRequest("token"));

        verify(sessions).logout("token");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void listingShowsTheCallersSessions() {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");
        when(sessions.list("a1", "s1")).thenReturn(List.of(new SessionView("s1", Client.WEB, "Chrome", now, now, true)));

        assertThat(controller.list(jwt).data())
                .containsExactly(new SessionResponse("s1", "web", "Chrome", now, now, true));
        verify(sessions).requireActive("a1", "s1");
    }

    @Test
    void revokingOthersKeepsTheCurrentSessionAfterCheckingIt() {
        var response = controller.revokeOthers(jwt);

        InOrder order = inOrder(sessions);
        order.verify(sessions).requireActive("a1", "s1");
        order.verify(sessions).revokeOthers("a1", "s1");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void revokingOneSessionActsOnThatSession() {
        var response = controller.revoke(jwt, "s2");

        verify(sessions).revoke("a1", "s2");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void aRevokedCallerCannotRevokeAnything() {
        doThrow(new AuthException(HttpStatus.UNAUTHORIZED, "REFRESH_INVALID", "revoked"))
                .when(sessions).requireActive("a1", "s1");

        assertThatThrownBy(() -> controller.revoke(jwt, "s2")).isInstanceOf(AuthException.class);
        verify(sessions, never()).revoke(any(), any());
    }
}
