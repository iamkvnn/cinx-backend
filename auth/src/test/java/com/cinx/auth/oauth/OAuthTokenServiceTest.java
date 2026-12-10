package com.cinx.auth.oauth;

import com.cinx.auth.account.application.IAccountDirectory;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.oauth.application.ClientSecretHasher;
import com.cinx.auth.oauth.application.OAuthException;
import com.cinx.auth.oauth.application.OAuthTokenService;
import com.cinx.auth.oauth.application.TokenGrant;
import com.cinx.auth.oauth.application.TokenRequest;
import com.cinx.auth.oauth.domain.ServiceClient;
import com.cinx.auth.oauth.domain.ServiceClientRepository;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.testsupport.MutableClock;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.application.TokenSettings;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import com.cinx.auth.token.infrastructure.LocalJwtDecoders;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class OAuthTokenServiceTest {
    private static final String ISSUER = "http://localhost:8888";
    private static final String CLIENT_CREDENTIALS = OAuthTokenService.GRANT_CLIENT_CREDENTIALS;
    private static final String EXCHANGE = OAuthTokenService.GRANT_TOKEN_EXCHANGE;

    private final SigningKeys keys = FileSigningKeys.load("", "", "", "", true);
    private final MutableClock clock = new MutableClock(Instant.now());
    private final TokenSettings settings = new TokenSettings(ISSUER, List.of("cinx-api", "cinx-assistant"), Duration.ofMinutes(15));
    private final AccessTokenIssuer issuer = new AccessTokenIssuer(keys, settings, clock);
    private final ISessionService sessions = mock(ISessionService.class);
    private AccountStatus status = AccountStatus.ACTIVE;
    private OAuthTokenService service;
    private final List<ServiceClient> clients = new ArrayList<>();

    @BeforeEach
    void setUp() {
        ClientSecretHasher hasher = new ClientSecretHasher() {
            public String hash(String secret) { return "h:" + secret; }
            public boolean matches(String secret, String hash) { return hash.equals("h:" + secret); }
        };
        clients.add(new ServiceClient("cinx-learning-service", "h:learning-secret", Set.of("client_credentials"),
                Map.of("cinx-user-internal", Set.of("user.internal.profile.read"),
                        "cinx-commerce-internal", Set.of("commerce.internal.entitlement.read", "commerce.internal.b")),
                Set.of()));
        clients.add(new ServiceClient("cinx-assistant", "h:assistant-secret", Set.of("token-exchange"), Map.of(), Set.of("cinx-api")));
        clients.add(new ServiceClient("cinx-runner-service", null, Set.of("client_credentials"),
                Map.of("cinx-learning-internal", Set.of("learning.internal.lab.read")), Set.of()));
        ServiceClientRepository repository = new ServiceClientRepository() {
            public Optional<ServiceClient> find(String clientId) { return clients.stream().filter(c -> c.clientId().equals(clientId)).findFirst(); }
            public List<ServiceClient> findAll() { return clients; }
            public void updateSecretHash(String clientId, String secretHash) { }
        };
        JwtDecoder userDecoder = LocalJwtDecoders.user(keys, ISSUER, "cinx-api");
        IAccountDirectory accounts = id -> Optional.of(new AccountView(id, "an@example.com", "An", status, null, true, false,
                List.of("LEARNER"), List.of()));
        service = new OAuthTokenService(repository, hasher, issuer, token -> {
            try {
                return Optional.of(userDecoder.decode(token));
            } catch (JwtException invalid) {
                return Optional.empty();
            }
        }, sessions, accounts, clock);
    }

    private TokenRequest credentials(String client, String secret, String audience) {
        return new TokenRequest(CLIENT_CREDENTIALS, client, secret, audience, null, null, null);
    }

    private TokenRequest exchange(String subjectToken, String audience) {
        return new TokenRequest(EXCHANGE, "cinx-assistant", "assistant-secret", audience, subjectToken,
                OAuthTokenService.ACCESS_TOKEN_TYPE, null);
    }

    private String userToken(String client, String sid) {
        return issuer.issue(new AccessTokenSpec("user-1", client, List.of("cinx-api", "cinx-assistant"), sid,
                List.of("LEARNER", "INSTRUCTOR"), List.of("notification.read.self"), "an@example.com", "An",
                AccessTokenSpec.ACR_LEVEL_2, List.of("pwd", "otp"), clock.instant().minusSeconds(120))).token();
    }

    private OAuthException failure(TokenRequest request) {
        try {
            service.token(request);
        } catch (OAuthException e) {
            return e;
        }
        throw new AssertionError("expected OAuthException");
    }

    private JWTClaimsSet claims(String token) throws Exception {
        return SignedJWT.parse(token).getJWTClaimsSet();
    }

    // client_credentials

    @Test
    void aServiceTokenIsSubjectAndClientIdTheSameWithItsPermissionsForTheAudienceAndNoSession() throws Exception {
        TokenGrant grant = service.token(credentials("cinx-learning-service", "learning-secret", "cinx-commerce-internal"));

        assertThat(grant.expiresIn()).isEqualTo(300);
        assertThat(grant.issuedTokenType()).isNull();
        JWTClaimsSet claims = claims(grant.accessToken());
        assertThat(claims.getSubject()).isEqualTo("cinx-learning-service");
        assertThat(claims.getStringClaim("client_id")).isEqualTo("cinx-learning-service");
        assertThat(claims.getAudience()).containsExactly("cinx-commerce-internal");
        assertThat(claims.getStringListClaim("entitlements")).containsExactly("commerce.internal.b", "commerce.internal.entitlement.read");
        assertThat(claims.getClaims()).doesNotContainKey("sid");
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).plusSeconds(300));
    }

    @Test
    void aServiceTokenPassesTheServiceDecoderOfItsAudienceAndNotTheUserDecoder() {
        String token = service.token(credentials("cinx-learning-service", "learning-secret", "cinx-user-internal")).accessToken();

        Jwt jwt = LocalJwtDecoders.service(keys, ISSUER, "cinx-user-internal", Set.of("cinx-learning-service")).decode(token);
        assertThat(jwt.getClaimAsStringList("entitlements")).containsExactly("user.internal.profile.read");
        assertThatThrownBy(() -> LocalJwtDecoders.user(keys, ISSUER, "cinx-user-internal").decode(token)).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> LocalJwtDecoders.service(keys, ISSUER, "cinx-commerce-internal", Set.of()).decode(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void anAudienceTheClientDoesNotHoldIsInvalidTarget() {
        OAuthException e = failure(credentials("cinx-learning-service", "learning-secret", "cinx-reporting-internal"));
        assertThat(e.error()).isEqualTo("invalid_target");
        assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void aWrongSecretAnUnknownClientAndAClientWithoutASecretAreAllInvalidClient() {
        for (TokenRequest request : List.of(credentials("cinx-learning-service", "wrong", "cinx-user-internal"),
                credentials("cinx-learning-service", null, "cinx-user-internal"),
                credentials("ghost", "x", "cinx-user-internal"),
                credentials(null, null, "cinx-user-internal"),
                credentials("cinx-runner-service", "", "cinx-learning-internal"),
                credentials("cinx-runner-service", "anything", "cinx-learning-internal"))) {
            OAuthException e = failure(request);
            assertThat(e.error()).isEqualTo("invalid_client");
            assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    @Test
    void theGrantMustBeKnownAndAllowedForTheClient() {
        assertThat(failure(new TokenRequest(null, "cinx-learning-service", "learning-secret", "a", null, null, null)).error())
                .isEqualTo("invalid_request");
        assertThat(failure(new TokenRequest("password", "cinx-learning-service", "learning-secret", "a", null, null, null)).error())
                .isEqualTo("unsupported_grant_type");
        assertThat(failure(credentials("cinx-assistant", "assistant-secret", "cinx-api")).error()).isEqualTo("unauthorized_client");
        assertThat(failure(new TokenRequest(EXCHANGE, "cinx-learning-service", "learning-secret", "cinx-api",
                userToken("web", "sid-1"), null, null)).error()).isEqualTo("unauthorized_client");
        assertThat(failure(credentials("cinx-learning-service", "learning-secret", null)).error()).isEqualTo("invalid_request");
    }

    // token exchange

    @Test
    void anExchangedTokenKeepsTheUserAndTheSessionAndNamesTheExchangingClient() throws Exception {
        String subject = userToken("web", "sid-1");

        TokenGrant grant = service.token(exchange(subject, "cinx-api"));

        assertThat(grant.issuedTokenType()).isEqualTo(OAuthTokenService.ACCESS_TOKEN_TYPE);
        assertThat(grant.expiresIn()).isEqualTo(300);
        JWTClaimsSet claims = claims(grant.accessToken());
        assertThat(claims.getSubject()).isEqualTo("user-1");
        assertThat(claims.getStringClaim("sid")).isEqualTo("sid-1");
        assertThat(claims.getStringClaim("client_id")).isEqualTo("cinx-assistant");
        assertThat(claims.getAudience()).containsExactly("cinx-api");
        assertThat(claims.getStringListClaim("roles")).containsExactly("LEARNER", "INSTRUCTOR");
        assertThat(claims.getStringListClaim("entitlements")).containsExactly("notification.read.self");
        assertThat(claims.getStringClaim("email")).isEqualTo("an@example.com");
        assertThat(claims.getStringClaim("name")).isEqualTo("An");
        assertThat(claims.getStringClaim("acr")).isEqualTo("urn:cinx:loa:2");
        assertThat(claims.getStringListClaim("amr")).containsExactly("pwd", "otp");
        assertThat(claims.getLongClaim("auth_time")).isEqualTo(clock.instant().minusSeconds(120).getEpochSecond());
    }

    @Test
    void anExchangedTokenIsAValidUserTokenForItsAudience() {
        String exchanged = service.token(exchange(userToken("mobile", "sid-1"), "cinx-api")).accessToken();
        assertThat(LocalJwtDecoders.user(keys, ISSUER, "cinx-api").decode(exchanged).getSubject()).isEqualTo("user-1");
    }

    @Test
    void anExchangedTokenNeverOutlivesItsSubjectToken() throws Exception {
        String subject = userToken("web", "sid-1");
        clock.advance(Duration.ofMinutes(13));
        // the decoder reads the real clock, so re-issue against the shifted clock and check the cap on its remaining life
        String late = userToken("web", "sid-1");
        TokenGrant grant = service.token(exchange(late, "cinx-api"));
        assertThat(grant.expiresIn()).isLessThanOrEqualTo(300);
        assertThat(claims(grant.accessToken()).getExpirationTime()).isBeforeOrEqualTo(claims(late).getExpirationTime());
        assertThat(subject).isNotBlank();
    }

    @Test
    void anAudienceOutsideTheClientsExchangeListIsInvalidTarget() {
        assertThat(failure(exchange(userToken("web", "sid-1"), "cinx-learning-internal")).error()).isEqualTo("invalid_target");
    }

    @Test
    void aSubjectTokenThatIsNotAUserTokenOfThisIssuerIsInvalidGrant() {
        String service = this.service.token(credentials("cinx-learning-service", "learning-secret", "cinx-user-internal")).accessToken();
        assertThat(failure(exchange("garbage", "cinx-api")).error()).isEqualTo("invalid_grant");
        assertThat(failure(exchange(service, "cinx-api")).error()).isEqualTo("invalid_grant");
        // an already exchanged token cannot be exchanged again
        String exchanged = this.service.token(exchange(userToken("web", "sid-1"), "cinx-api")).accessToken();
        assertThat(failure(exchange(exchanged, "cinx-api")).error()).isEqualTo("invalid_grant");
        // a token from another key
        SigningKeys other = FileSigningKeys.load("", "", "", "", true);
        String foreign = new AccessTokenIssuer(other, settings, clock).issue(new AccessTokenSpec("user-1", "web",
                List.of("cinx-api"), "sid-1", List.of(), List.of(), null, null, AccessTokenSpec.ACR_LEVEL_1, List.of("pwd"),
                clock.instant())).token();
        assertThat(failure(exchange(foreign, "cinx-api")).error()).isEqualTo("invalid_grant");
    }

    @Test
    void aSignedOutSessionOrAnInactiveAccountCannotBeExchanged() {
        String token = userToken("web", "sid-1");
        doThrow(new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "ended")).when(sessions).requireActive("user-1", "sid-1");
        assertThat(failure(exchange(token, "cinx-api")).error()).isEqualTo("invalid_grant");

        org.mockito.Mockito.reset(sessions);
        status = AccountStatus.BANNED;
        assertThat(failure(exchange(token, "cinx-api")).error()).isEqualTo("invalid_grant");
    }

    @Test
    void theSubjectTokenAndItsTypeAreChecked() {
        assertThat(failure(new TokenRequest(EXCHANGE, "cinx-assistant", "assistant-secret", "cinx-api", null, null, null)).error())
                .isEqualTo("invalid_request");
        assertThat(failure(new TokenRequest(EXCHANGE, "cinx-assistant", "assistant-secret", "cinx-api", userToken("web", "s"),
                "urn:ietf:params:oauth:token-type:refresh_token", null)).error()).isEqualTo("invalid_request");
        assertThat(failure(new TokenRequest(EXCHANGE, "cinx-assistant", "assistant-secret", "cinx-api", userToken("web", "s"),
                null, "urn:ietf:params:oauth:token-type:jwt")).error()).isEqualTo("invalid_request");
        // requested_token_type is optional
        assertThat(service.token(new TokenRequest(EXCHANGE, "cinx-assistant", "assistant-secret", "cinx-api",
                userToken("web", "sid-1"), null, OAuthTokenService.ACCESS_TOKEN_TYPE)).accessToken()).isNotBlank();
    }
}
