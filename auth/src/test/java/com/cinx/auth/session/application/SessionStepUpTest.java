package com.cinx.auth.session.application;

import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import com.cinx.auth.testsupport.InMemoryStores;
import com.cinx.auth.testsupport.MutableClock;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import com.cinx.auth.token.application.TokenSettings;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import com.cinx.common.security.CinxMfaVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Challenges, step-up, and the level-2 claims that {@code CinxMfaVerifier} checks. */
class SessionStepUpTest {
    private final MutableClock clock = new MutableClock(Instant.now());
    private final InMemoryStores.Sessions sessions = new InMemoryStores.Sessions();
    private final InMemoryStores.RefreshTokens tokens = new InMemoryStores.RefreshTokens();
    private final InMemoryStores.Challenges challenges = new InMemoryStores.Challenges();
    private SessionService service;

    @BeforeEach
    void setUp() {
        AccessTokenIssuer issuer = new AccessTokenIssuer(FileSigningKeys.load("", "", "", "", true),
                new TokenSettings("http://localhost:8888", List.of("cinx-api"), Duration.ofMinutes(15)), clock);
        service = new SessionService(sessions, tokens, challenges, id -> Optional.of(new AccountView(id, "a@example.com", "An",
                AccountStatus.ACTIVE, null, true, true, List.of("PLATFORM_ADMIN"), List.of())), issuer, clock);
    }

    private IssuedTokens level1() {
        return service.start(new StartSessionCommand("a1", Client.ADMIN, "Mac", AccessTokenSpec.ACR_LEVEL_1, List.of("pwd")));
    }

    private boolean satisfiesStepUp(IssuedTokens issued) throws Exception {
        Map<String, Object> claims = new java.util.HashMap<>(SignedJWT.parse(issued.accessToken()).getJWTClaimsSet().getClaims());
        claims.keySet().removeAll(List.of("iat", "exp", "nbf"));
        Jwt jwt = Jwt.withTokenValue(issued.accessToken()).header("alg", "RS256").claims(c -> c.putAll(claims)).build();
        return new CinxMfaVerifier().isSatisfied(new JwtAuthenticationToken(jwt, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_PLATFORM_ADMIN"))));
    }

    @Test
    void aLevelOneTokenDoesNotSatisfyTheStepUpCheck() throws Exception {
        assertThat(satisfiesStepUp(level1())).isFalse();
    }

    @Test
    void stepUpGivesTheSameSessionALevelTwoTokenThatSatisfiesTheVerifier() throws Exception {
        IssuedTokens before = level1();

        IssuedTokens after = service.stepUp("a1", before.sessionId());

        assertThat(after.sessionId()).isEqualTo(before.sessionId());
        var claims = SignedJWT.parse(after.accessToken()).getJWTClaimsSet();
        assertThat(claims.getStringClaim("acr")).isEqualTo("urn:cinx:loa:2");
        assertThat(claims.getStringListClaim("amr")).containsExactly("pwd", "otp");
        assertThat(claims.getLongClaim("auth_time")).isEqualTo(clock.instant().getEpochSecond());
        assertThat(satisfiesStepUp(after)).isTrue();
    }

    @Test
    void refreshKeepsTheLevelAndAuthTimeSoTheTokenStaysSatisfyingForFifteenMinutesOnly() throws Exception {
        IssuedTokens stepped = service.stepUp("a1", level1().sessionId());
        long authTime = SignedJWT.parse(stepped.accessToken()).getJWTClaimsSet().getLongClaim("auth_time");
        clock.advance(Duration.ofMinutes(5));

        IssuedTokens refreshed = service.refresh(stepped.refreshToken());

        var claims = SignedJWT.parse(refreshed.accessToken()).getJWTClaimsSet();
        assertThat(claims.getStringClaim("acr")).isEqualTo("urn:cinx:loa:2");
        assertThat(claims.getLongClaim("auth_time")).isEqualTo(authTime);
        assertThat(satisfiesStepUp(refreshed)).isTrue();
    }

    @Test
    @Tag("TC-ADM-01-03")
    void aSessionThatFinishedWithOtpCarriesLevelTwoFromTheStart() throws Exception {
        IssuedTokens issued = service.start(new StartSessionCommand("a1", Client.ADMIN, "Mac", AccessTokenSpec.ACR_LEVEL_2,
                List.of("google", "otp")));
        assertThat(satisfiesStepUp(issued)).isTrue();
    }

    @Test
    void stepUpOnAnotherAccountsOrARevokedSessionIsRefused() {
        IssuedTokens mine = level1();
        assertThatThrownBy(() -> service.stepUp("someone-else", mine.sessionId())).isInstanceOf(AuthException.class);
        service.revoke("a1", mine.sessionId());
        assertThatThrownBy(() -> service.stepUp("a1", mine.sessionId())).isInstanceOf(AuthException.class);
    }

    @Test
    void anOpenChallengeIsReturnedWithTheWayTheUserAlreadyProvedThemselves() {
        String token = service.challenge("a1", MfaChallenge.Kind.MFA_REQUIRED, Client.ADMIN, "Mac", "google").challengeToken();

        ChallengeInfo info = service.openChallenge(token, MfaChallenge.Kind.MFA_REQUIRED);

        assertThat(info.accountId()).isEqualTo("a1");
        assertThat(info.firstFactor()).isEqualTo("google");
        assertThat(info.client()).isEqualTo(Client.ADMIN);
        assertThat(info.deviceName()).isEqualTo("Mac");
    }

    private AuthException invalid(Runnable action) {
        try {
            action.run();
        } catch (AuthException e) {
            return e;
        }
        throw new AssertionError("expected AuthException");
    }

    @Test
    void aChallengeIsSingleUse() {
        String token = service.challenge("a1", MfaChallenge.Kind.MFA_REQUIRED, Client.ADMIN, null, "pwd").challengeToken();
        service.finishChallenge(token);

        AuthException e = invalid(() -> service.openChallenge(token, MfaChallenge.Kind.MFA_REQUIRED));
        assertThat(e.code()).isEqualTo("CHALLENGE_INVALID");
        assertThat(e.status().value()).isEqualTo(401);
    }

    @Test
    void aChallengeExpiresAfterFiveMinutes() {
        String token = service.challenge("a1", MfaChallenge.Kind.MFA_REQUIRED, Client.ADMIN, null, "pwd").challengeToken();
        clock.advance(Duration.ofMinutes(5).minusSeconds(1));
        service.openChallenge(token, MfaChallenge.Kind.MFA_REQUIRED);
        clock.advance(Duration.ofSeconds(1));
        assertThat(invalid(() -> service.openChallenge(token, MfaChallenge.Kind.MFA_REQUIRED)).code()).isEqualTo("CHALLENGE_INVALID");
    }

    @Test
    void aChallengeIsVoidAfterFiveWrongCodes() {
        String token = service.challenge("a1", MfaChallenge.Kind.MFA_REQUIRED, Client.ADMIN, null, "pwd").challengeToken();
        for (int i = 0; i < 4; i++) {
            service.failChallenge(token);
            service.openChallenge(token, MfaChallenge.Kind.MFA_REQUIRED);
        }
        service.failChallenge(token);
        assertThat(invalid(() -> service.openChallenge(token, MfaChallenge.Kind.MFA_REQUIRED)).code()).isEqualTo("CHALLENGE_INVALID");
    }

    @Test
    void aChallengeOfAnotherKindAndAnUnknownTokenAreRefused() {
        String setup = service.challenge("a1", MfaChallenge.Kind.MFA_SETUP_REQUIRED, Client.ADMIN, null, "pwd").challengeToken();
        assertThat(invalid(() -> service.openChallenge(setup, MfaChallenge.Kind.MFA_REQUIRED)).code()).isEqualTo("CHALLENGE_INVALID");
        assertThat(invalid(() -> service.openChallenge("nope", MfaChallenge.Kind.MFA_REQUIRED)).code()).isEqualTo("CHALLENGE_INVALID");
    }
}
