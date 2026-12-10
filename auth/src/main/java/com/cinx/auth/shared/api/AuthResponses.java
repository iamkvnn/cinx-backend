package com.cinx.auth.shared.api;

import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.shared.api.dto.MfaChallengeResponse;
import com.cinx.auth.shared.api.dto.TokenResponse;

/** Maps sign-in results to the contract's TokenResponse and MfaChallenge bodies. */
public final class AuthResponses {
    private AuthResponses() {
    }

    public static TokenResponse tokens(IssuedTokens issued) {
        return new TokenResponse("AUTHENTICATED", issued.accessToken(), issued.expiresIn(), issued.refreshToken(),
                issued.refreshExpiresIn(), "Bearer", issued.sessionId(),
                new TokenResponse.User(issued.user().id(), issued.user().email(), issued.user().name(), issued.user().roles()));
    }

    /** A TokenResponse or an MfaChallenge, whichever the sign-in ended in. */
    public static Object outcome(AuthOutcome outcome) {
        return switch (outcome) {
            case AuthOutcome.Authenticated authenticated -> tokens(authenticated.tokens());
            case AuthOutcome.Challenged challenged ->
                    new MfaChallengeResponse(challenged.kind().name(), challenged.challengeToken(), challenged.expiresIn());
        };
    }
}
