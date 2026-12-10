package com.cinx.auth.session.application;

import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.domain.Client;

import java.util.List;

/** Sessions, refresh tokens and second-factor challenges. */
public interface ISessionService {
    IssuedTokens start(StartSessionCommand command);

    /** Rotates the refresh token. A reused token revokes the whole session. */
    IssuedTokens refresh(String refreshToken);

    /** Revokes the session that owns the token; quiet when the token is unknown. */
    void logout(String refreshToken);

    /** Pauses a sign-in for a second-factor step; {@code firstFactor} (pwd or google) is the amr value so far. */
    AuthOutcome.Challenged challenge(String accountId, MfaChallenge.Kind kind, Client client, String deviceName,
                                     String firstFactor);

    /** The challenge if it is of this kind, unused, unexpired and under 5 wrong codes; otherwise 401 CHALLENGE_INVALID. */
    ChallengeInfo openChallenge(String challengeToken, MfaChallenge.Kind kind);

    /** Counts a wrong code against the challenge; the fifth voids it. */
    void failChallenge(String challengeToken);

    /** Marks the challenge used. */
    void finishChallenge(String challengeToken);

    /** Level 2 on the same session (auth_time = now), with a fresh access token and refresh token. */
    IssuedTokens stepUp(String accountId, String sessionId);

    List<SessionView> list(String accountId, String currentSessionId);

    void revoke(String accountId, String sessionId);

    /** Revokes every session of the account except {@code keepSessionId} (null keeps none). */
    void revokeOthers(String accountId, String keepSessionId);

    /** Throws REFRESH_INVALID-style 401 when the session behind an access token was revoked or expired. */
    void requireActive(String accountId, String sessionId);
}
