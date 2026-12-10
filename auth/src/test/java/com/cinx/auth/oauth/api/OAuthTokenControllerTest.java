package com.cinx.auth.oauth.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.auth.oauth.application.OAuthException;
import com.cinx.auth.oauth.application.OAuthTokenService;
import com.cinx.auth.oauth.application.TokenGrant;
import com.cinx.auth.oauth.application.TokenRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class OAuthTokenControllerTest {
    private final OAuthTokenService tokens = mock(OAuthTokenService.class);
    private final OAuthTokenController controller = new OAuthTokenController(tokens);
    private final Map<String, String> form = Map.of("grant_type", "client_credentials", "client_id", "form-id",
            "client_secret", "form-secret", "audience", "cinx-user");

    private static String basic(String value) {
        return "basic " + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private TokenRequest requestFor(String authorization) {
        when(tokens.token(any())).thenReturn(new TokenGrant("jwt", 300, null));
        controller.token(form, authorization);
        ArgumentCaptor<TokenRequest> request = ArgumentCaptor.forClass(TokenRequest.class);
        verify(tokens).token(request.capture());
        return request.getValue();
    }

    @Test
    void aBasicHeaderOverridesTheFormCredentialsAndKeepsColonsInTheSecret() {
        TokenRequest request = requestFor(basic("header-id:se:cret"));

        assertThat(request.clientId()).isEqualTo("header-id");
        assertThat(request.clientSecret()).isEqualTo("se:cret");
        assertThat(request.grantType()).isEqualTo("client_credentials");
        assertThat(request.audience()).isEqualTo("cinx-user");
    }

    @Test
    void aBasicHeaderWithoutAColonFallsBackToTheForm() {
        assertThat(requestFor(basic("nocolon")).clientId()).isEqualTo("form-id");
    }

    @Test
    void aMalformedBasicHeaderFallsBackToTheForm() {
        assertThat(requestFor("Basic %%%").clientSecret()).isEqualTo("form-secret");
    }

    @Test
    void aBearerHeaderIsIgnored() {
        assertThat(requestFor("Bearer abc").clientId()).isEqualTo("form-id");
    }

    @Test
    void theGrantIsABareUncachedBody() {
        when(tokens.token(any())).thenReturn(new TokenGrant("jwt", 300, null));

        ResponseEntity<Map<String, Object>> response = controller.token(form, null);

        assertThat(response.getBody()).containsExactly(Map.entry("access_token", "jwt"), Map.entry("token_type", "Bearer"),
                Map.entry("expires_in", 300L));
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getHeaders().getPragma()).isEqualTo("no-cache");
    }

    @Test
    void anExchangeReportsTheIssuedTokenType() {
        when(tokens.token(any())).thenReturn(new TokenGrant("jwt", 300, OAuthTokenService.ACCESS_TOKEN_TYPE));

        assertThat(controller.token(form, null).getBody())
                .containsEntry("issued_token_type", OAuthTokenService.ACCESS_TOKEN_TYPE);
    }

    @Test
    void onlyAnUnauthorizedFailureChallengesForBasicCredentials() {
        var unauthorized = controller.failed(new OAuthException(HttpStatus.UNAUTHORIZED, "invalid_client", "bad secret"));
        var badRequest = controller.failed(new OAuthException(HttpStatus.BAD_REQUEST, "invalid_request", "no grant"));

        assertThat(unauthorized.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unauthorized.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Basic realm=\"cinx-auth\"");
        assertThat(unauthorized.getBody()).containsEntry("error", "invalid_client").containsEntry("error_description", "bad secret");
        assertThat(badRequest.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isNull();
        assertThat(badRequest.getHeaders().getCacheControl()).isEqualTo("no-store");
    }
}
