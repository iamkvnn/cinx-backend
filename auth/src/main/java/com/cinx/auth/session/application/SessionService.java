package com.cinx.auth.session.application;

import com.cinx.auth.account.application.IAccountDirectory;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.session.domain.AuthSession;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.session.domain.MfaChallengeRepository;
import com.cinx.auth.session.domain.RefreshToken;
import com.cinx.auth.session.domain.RefreshTokenRepository;
import com.cinx.auth.session.domain.SessionRepository;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.application.OpaqueTokens;
import com.cinx.auth.shared.domain.Client;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import com.cinx.auth.token.application.IssuedAccessToken;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = AuthException.class)
public class SessionService implements ISessionService {
    private final SessionRepository sessions;
    private final RefreshTokenRepository refreshTokens;
    private final MfaChallengeRepository challenges;
    private final IAccountDirectory accounts;
    private final AccessTokenIssuer issuer;
    private final Clock clock;

    @Override
    public IssuedTokens start(StartSessionCommand command) {
        Instant now = clock.instant();
        AccountView account = accounts.find(command.accountId()).orElseThrow(SessionService::refreshInvalid);
        AuthSession session = sessions.save(AuthSession.start(command.accountId(), command.client(),
                command.deviceName(), command.acr(), command.amr(), now));
        return issue(account, session, now);
    }

    @Override
    public IssuedTokens refresh(String refreshToken) {
        Instant now = clock.instant();
        RefreshToken token = refreshTokens.lockByHash(OpaqueTokens.hash(refreshToken)).orElseThrow(SessionService::refreshInvalid);
        AuthSession session = sessions.lockById(token.getSessionId()).orElseThrow(SessionService::refreshInvalid);
        if (!session.isActive(now)) throw refreshInvalid();
        if (token.isUsed()) {
            session.revoke(now);
            sessions.save(session);
            throw refreshInvalid();
        }
        AccountView account = accounts.find(session.getAccountId()).orElse(null);
        if (account == null || account.status() != AccountStatus.ACTIVE) {
            session.revoke(now);
            sessions.save(session);
            throw refreshInvalid();
        }
        session.touch(now);
        sessions.save(session);
        IssuedTokens issued = issue(account, session, now);
        token.markUsed(now, OpaqueTokens.hash(issued.refreshToken()));
        refreshTokens.save(token);
        return issued;
    }

    @Override
    public void logout(String refreshToken) {
        refreshTokens.lockByHash(OpaqueTokens.hash(refreshToken))
                .flatMap(token -> sessions.lockById(token.getSessionId()))
                .ifPresent(session -> {
                    session.revoke(clock.instant());
                    sessions.save(session);
                });
    }

    @Override
    public AuthOutcome.Challenged challenge(String accountId, MfaChallenge.Kind kind, Client client, String deviceName,
                                            String firstFactor) {
        String token = OpaqueTokens.generate();
        challenges.save(MfaChallenge.issue(OpaqueTokens.hash(token), accountId, kind, client, deviceName, firstFactor,
                clock.instant()));
        return new AuthOutcome.Challenged(kind, token, MfaChallenge.LIFETIME.toSeconds());
    }

    @Override
    public ChallengeInfo openChallenge(String challengeToken, MfaChallenge.Kind kind) {
        MfaChallenge challenge = challenges.lockByHash(OpaqueTokens.hash(challengeToken))
                .filter(found -> found.getKind() == kind && found.isOpen(clock.instant()))
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "CHALLENGE_INVALID",
                        "The sign-in step expired. Sign in again"));
        return new ChallengeInfo(challenge.getAccountId(), challenge.getKind(), challenge.getClient(),
                challenge.getDeviceName(), challenge.getFirstFactor());
    }

    @Override
    public void failChallenge(String challengeToken) {
        challenges.lockByHash(OpaqueTokens.hash(challengeToken)).ifPresent(challenge -> {
            challenge.setAttempts(challenge.getAttempts() + 1);
            challenges.save(challenge);
        });
    }

    @Override
    public void finishChallenge(String challengeToken) {
        challenges.lockByHash(OpaqueTokens.hash(challengeToken)).ifPresent(challenge -> {
            challenge.setConsumedAt(clock.instant());
            challenges.save(challenge);
        });
    }

    @Override
    public IssuedTokens stepUp(String accountId, String sessionId) {
        Instant now = clock.instant();
        AuthSession session = sessions.lockById(sessionId)
                .filter(found -> found.getAccountId().equals(accountId) && found.isActive(now))
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "The session has ended"));
        AccountView account = accounts.find(accountId).orElseThrow(SessionService::refreshInvalid);
        session.stepUp(now);
        sessions.save(session);
        return issue(account, session, now);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SessionView> list(String accountId, String currentSessionId) {
        return sessions.findActiveByAccount(accountId, clock.instant()).stream()
                .sorted(Comparator.comparing(AuthSession::getLastUsedAt).reversed())
                .map(session -> new SessionView(session.getId(), session.getClient(), session.getDeviceName(),
                        session.getCreatedAt(), session.getLastUsedAt(), session.getId().equals(currentSessionId)))
                .toList();
    }

    @Override
    public void revoke(String accountId, String sessionId) {
        Instant now = clock.instant();
        AuthSession session = sessions.lockById(sessionId)
                .filter(found -> found.getAccountId().equals(accountId) && found.isActive(now))
                .orElseThrow(() -> new AuthException(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "Session not found"));
        session.revoke(now);
        sessions.save(session);
    }

    @Override
    public void revokeOthers(String accountId, String keepSessionId) {
        Instant now = clock.instant();
        sessions.findActiveByAccount(accountId, now).stream()
                .filter(session -> !session.getId().equals(keepSessionId))
                .forEach(session -> {
                    session.revoke(now);
                    sessions.save(session);
                });
    }

    @Override
    @Transactional(readOnly = true)
    public void requireActive(String accountId, String sessionId) {
        boolean active = sessionId != null && sessions.findById(sessionId)
                .filter(session -> session.getAccountId().equals(accountId) && session.isActive(clock.instant()))
                .isPresent();
        if (!active) throw new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "The session has ended");
    }

    private IssuedTokens issue(AccountView account, AuthSession session, Instant now) {
        IssuedAccessToken access = issuer.issue(new AccessTokenSpec(account.id(), session.getClient().value(),
                issuer.userAudience(), session.getId(), account.roles(), account.entitlements(), account.email(),
                account.displayName(), session.getAcr(), session.getAmr(), session.getAuthTime()));
        String refresh = OpaqueTokens.generate();
        refreshTokens.save(RefreshToken.issue(OpaqueTokens.hash(refresh), session.getId(), now));
        return new IssuedTokens(access.token(), issuer.expiresInSeconds(), refresh,
                AuthSession.IDLE_LIFETIME.toSeconds(), session.getId(),
                new IssuedTokens.User(account.id(), account.email(), account.displayName(), account.roles()));
    }

    private static AuthException refreshInvalid() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "REFRESH_INVALID", "The refresh token is not valid");
    }
}
