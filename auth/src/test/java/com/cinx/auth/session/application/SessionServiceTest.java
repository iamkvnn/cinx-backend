package com.cinx.auth.session.application;

import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.session.domain.AuthSession;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.application.OpaqueTokens;
import com.cinx.auth.shared.domain.Client;
import com.cinx.auth.testsupport.InMemoryStores;
import com.cinx.auth.testsupport.MutableClock;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import com.cinx.auth.token.application.TokenSettings;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionServiceTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final InMemoryStores.Sessions sessions = new InMemoryStores.Sessions();
    private final InMemoryStores.RefreshTokens tokens = new InMemoryStores.RefreshTokens();
    private final InMemoryStores.Challenges challenges = new InMemoryStores.Challenges();
    private AccountStatus status = AccountStatus.ACTIVE;
    private SessionService service;

    @BeforeEach
    void setUp() {
        AccessTokenIssuer issuer = new AccessTokenIssuer(FileSigningKeys.load("", "", "", "", true),
                new TokenSettings("http://localhost:8888", List.of("cinx-api", "cinx-assistant"), Duration.ofMinutes(15)), clock);
        service = new SessionService(sessions, tokens, challenges, id -> Optional.of(new AccountView(id, "an@example.com",
                "An", status, null, true, false, List.of("LEARNER"), List.of("notification.read.self"))), issuer, clock);
    }

    private IssuedTokens signIn(String accountId, Client client) {
        return service.start(new StartSessionCommand(accountId, client, "iPhone", AccessTokenSpec.ACR_LEVEL_1, List.of("pwd")));
    }

    @Test
    void startIssuesAnAccessTokenBoundToTheNewSession() throws Exception {
        IssuedTokens issued = signIn("a1", Client.MOBILE);
        var claims = SignedJWT.parse(issued.accessToken()).getJWTClaimsSet();
        assertThat(claims.getStringClaim("sid")).isEqualTo(issued.sessionId());
        assertThat(claims.getStringClaim("client_id")).isEqualTo("mobile");
        assertThat(issued.expiresIn()).isEqualTo(900);
        assertThat(issued.refreshExpiresIn()).isEqualTo(30L * 24 * 3600);
        assertThat(tokens.byHash).containsKey(OpaqueTokens.hash(issued.refreshToken()));
        assertThat(tokens.byHash.values()).noneMatch(t -> t.getHash().equals(issued.refreshToken()));
    }

    @Test
    void refreshRotatesTheTokenAndKeepsTheSession() {
        IssuedTokens first = signIn("a1", Client.WEB);
        clock.advance(Duration.ofMinutes(20));
        IssuedTokens second = service.refresh(first.refreshToken());
        assertThat(second.sessionId()).isEqualTo(first.sessionId());
        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
        assertThat(tokens.byHash.get(OpaqueTokens.hash(first.refreshToken())).isUsed()).isTrue();
        assertThat(tokens.byHash.get(OpaqueTokens.hash(first.refreshToken())).getReplacedBy())
                .isEqualTo(OpaqueTokens.hash(second.refreshToken()));
        assertThat(service.refresh(second.refreshToken()).sessionId()).isEqualTo(first.sessionId());
    }

    @Test
    void reusingAUsedRefreshTokenRevokesTheWholeSession() {
        IssuedTokens first = signIn("a1", Client.WEB);
        IssuedTokens second = service.refresh(first.refreshToken());

        assertThatThrownBy(() -> service.refresh(first.refreshToken()))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("REFRESH_INVALID"));
        assertThat(sessions.byId.get(first.sessionId()).getRevokedAt()).isNotNull();
        // the newest token of that session no longer works either
        assertThatThrownBy(() -> service.refresh(second.refreshToken())).isInstanceOf(AuthException.class);
    }

    @Test
    void anUnknownRefreshTokenIsInvalid() {
        assertThatThrownBy(() -> service.refresh("nope"))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.status().value()).isEqualTo(401));
    }

    @Test
    void aSessionIdleForThirtyDaysExpires() {
        IssuedTokens first = signIn("a1", Client.WEB);
        clock.advance(Duration.ofDays(30).plusSeconds(1));
        assertThatThrownBy(() -> service.refresh(first.refreshToken())).isInstanceOf(AuthException.class);
    }

    @Test
    void eachRefreshRestartsTheIdleClock() {
        IssuedTokens token = signIn("a1", Client.WEB);
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofDays(25));
            token = service.refresh(token.refreshToken());
        }
        assertThat(sessions.byId.get(token.sessionId()).isActive(clock.instant())).isTrue();
    }

    @Test
    void refreshIsRefusedAndTheSessionEndedWhenTheAccountIsNoLongerActive() {
        IssuedTokens first = signIn("a1", Client.WEB);
        status = AccountStatus.BANNED;
        assertThatThrownBy(() -> service.refresh(first.refreshToken())).isInstanceOf(AuthException.class);
        assertThat(sessions.byId.get(first.sessionId()).getRevokedAt()).isNotNull();
    }

    @Test
    void logoutRevokesTheSessionAndIsQuietForAnUnknownToken() {
        IssuedTokens first = signIn("a1", Client.WEB);
        service.logout("unknown");
        service.logout(first.refreshToken());
        assertThat(sessions.byId.get(first.sessionId()).isActive(clock.instant())).isFalse();
        assertThatThrownBy(() -> service.refresh(first.refreshToken())).isInstanceOf(AuthException.class);
    }

    @Test
    @Tag("TC-OA-05-01")
    void aRevokedDeviceFailsItsNextRefreshWhileItsAccessTokenRunsToItsFifteenMinutes() throws Exception {
        IssuedTokens phone = signIn("a1", Client.MOBILE);
        IssuedTokens web = signIn("a1", Client.WEB);
        service.revoke("a1", phone.sessionId());

        assertThatThrownBy(() -> service.refresh(phone.refreshToken()))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.status().value()).isEqualTo(401));
        var claims = SignedJWT.parse(phone.accessToken()).getJWTClaimsSet();
        assertThat(claims.getExpirationTime().toInstant().getEpochSecond() - claims.getIssueTime().toInstant().getEpochSecond())
                .isEqualTo(900);
        assertThat(claims.getExpirationTime().toInstant()).isAfter(clock.instant());
        assertThat(service.refresh(web.refreshToken()).sessionId()).isEqualTo(web.sessionId());
    }

    @Test
    void listFlagsTheCurrentSessionAndHidesRevokedOnes() {
        IssuedTokens phone = signIn("a1", Client.MOBILE);
        clock.advance(Duration.ofMinutes(1));
        IssuedTokens web = signIn("a1", Client.WEB);
        IssuedTokens other = signIn("a2", Client.WEB);
        service.revoke("a1", phone.sessionId());

        List<SessionView> views = service.list("a1", web.sessionId());
        assertThat(views).extracting(SessionView::id).containsExactly(web.sessionId());
        assertThat(views.get(0).current()).isTrue();
        assertThat(service.list("a2", null)).extracting(SessionView::id).containsExactly(other.sessionId());
    }

    @Test
    void aSessionOfAnotherAccountCannotBeRevoked() {
        IssuedTokens mine = signIn("a1", Client.WEB);
        IssuedTokens theirs = signIn("a2", Client.WEB);
        assertThatThrownBy(() -> service.revoke("a1", theirs.sessionId()))
                .isInstanceOfSatisfying(AuthException.class, e -> {
                    assertThat(e.code()).isEqualTo("SESSION_NOT_FOUND");
                    assertThat(e.status().value()).isEqualTo(404);
                });
        assertThat(sessions.byId.get(theirs.sessionId()).isActive(clock.instant())).isTrue();
        assertThat(mine.sessionId()).isNotEqualTo(theirs.sessionId());
    }

    @Test
    void revokeOthersKeepsOnlyTheCurrentSession() {
        IssuedTokens a = signIn("a1", Client.WEB);
        IssuedTokens b = signIn("a1", Client.MOBILE);
        IssuedTokens c = signIn("a1", Client.ADMIN);
        service.revokeOthers("a1", b.sessionId());
        assertThat(sessions.byId.get(a.sessionId()).isActive(clock.instant())).isFalse();
        assertThat(sessions.byId.get(c.sessionId()).isActive(clock.instant())).isFalse();
        assertThat(sessions.byId.get(b.sessionId()).isActive(clock.instant())).isTrue();
    }

    @Test
    void requireActiveRejectsARevokedSession() {
        IssuedTokens a = signIn("a1", Client.WEB);
        service.requireActive("a1", a.sessionId());
        service.revoke("a1", a.sessionId());
        assertThatThrownBy(() -> service.requireActive("a1", a.sessionId())).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> service.requireActive("a1", null)).isInstanceOf(AuthException.class);
    }

    @Test
    void aChallengeStoresOnlyTheHashAndLivesFiveMinutes() {
        AuthOutcome.Challenged challenged = service.challenge("a1", MfaChallenge.Kind.MFA_REQUIRED, Client.ADMIN, "Mac", "pwd");
        assertThat(challenged.expiresIn()).isEqualTo(300);
        MfaChallenge stored = challenges.byHash.get(OpaqueTokens.hash(challenged.challengeToken()));
        assertThat(stored.getKind()).isEqualTo(MfaChallenge.Kind.MFA_REQUIRED);
        assertThat(stored.getExpiresAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(5)));
        assertThat(challenges.byHash).doesNotContainKey(challenged.challengeToken());
    }

    @Test
    void sessionsAreNotSharedBetweenStartCalls() {
        AuthSession first = sessions.byId.get(signIn("a1", Client.WEB).sessionId());
        AuthSession second = sessions.byId.get(signIn("a1", Client.WEB).sessionId());
        assertThat(first.getId()).isNotEqualTo(second.getId());
    }
}
